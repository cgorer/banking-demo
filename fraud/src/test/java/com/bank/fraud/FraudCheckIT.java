package com.bank.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class FraudCheckIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String BLACKLISTED = "TR100006400000000000009001";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  private FraudCheckClient fraud;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    fraud = new FraudCheckClient(port);
  }

  @Test
  void ac03_amountAtTheLimitIsApproved() {
    var response = fraud.check(transferId, RECEIVER, "50000.00");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/decision")).isEqualTo("APPROVED");
    assertThat(response.json("/transferId")).isEqualTo(transferId.toString());
  }

  @Test
  void ac03_amountAboveTheLimitIsRejected() {
    var response = fraud.check(transferId, RECEIVER, "50000.01");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.json("/code")).isEqualTo("FRAUD_LIMIT_EXCEEDED");
  }

  @Test
  void ac04_blacklistedReceiverIsRejected() {
    var response = fraud.check(transferId, BLACKLISTED, "100.00");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.json("/code")).isEqualTo("FRAUD_BLACKLISTED");
  }

  @Test
  void limitIsReportedWhenReceiverIsAlsoBlacklisted() {
    var response = fraud.check(transferId, BLACKLISTED, "50000.01");

    assertThat(response.json("/code")).isEqualTo("FRAUD_LIMIT_EXCEEDED");
  }

  @Test
  void ac28_repeatedCallReturnsTheSameRejection() {
    var first = fraud.check(transferId, RECEIVER, "50000.01");
    var second = fraud.check(transferId, RECEIVER, "50000.01");

    assertThat(second).isEqualTo(first);
    assertThat(savedChecks()).isEqualTo(1);
  }

  @Test
  void ac28_storedApprovalSurvivesLaterBlacklisting() {
    var receiver = "TR270006400000000000002002";
    var first = fraud.check(transferId, receiver, "100.00");
    jdbc.sql("INSERT INTO blacklist (iban) VALUES (?)").param(receiver).update();
    try {
      var second = fraud.check(transferId, receiver, "100.00");

      assertThat(first.status()).isEqualTo(200);
      assertThat(second).isEqualTo(first);
    } finally {
      jdbc.sql("DELETE FROM blacklist WHERE iban = ?").param(receiver).update();
    }
  }

  @Test
  void ac28_concurrentIdenticalCallsStoreOneDecision() throws Exception {
    Callable<FraudCheckClient.Response> call = () -> fraud.check(transferId, RECEIVER, "100.00");
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList());

      for (var result : results) {
        assertThat(result.get().status()).isEqualTo(200);
      }
    }
    assertThat(savedChecks()).isEqualTo(1);
  }

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    var first = fraud.check(transferId, RECEIVER, "100.00");

    var otherAmount = fraud.check(transferId, RECEIVER, "50000.01");
    var otherReceiver = fraud.check(transferId, BLACKLISTED, "100.00");

    assertThat(otherAmount.status()).isEqualTo(409);
    assertThat(otherAmount.json("/code")).isEqualTo("IDEMPOTENCY_CONFLICT");
    assertThat(otherReceiver.status()).isEqualTo(409);
    assertThat(fraud.check(transferId, RECEIVER, "100.00")).isEqualTo(first);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "not json",
        "{\"receiverIban\":\"TR540006400000000000002001\"}",
        "{\"amount\":\"100.00\"}",
        "{\"receiverIban\":null,\"amount\":\"100.00\"}",
        "{\"receiverIban\":\"TR550006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"0.00\"}",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"-1.00\"}",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.001\"}",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100\"}",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":100.25}"
      })
  void invalidRequestIsRejectedWithoutBeingStored(String body) {
    var response = fraud.send(transferId.toString(), body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedChecks()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1", "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId) {
    var before = allSavedChecks();
    var body = "{\"receiverIban\":\"%s\",\"amount\":\"100.00\"}".formatted(RECEIVER);

    var response = fraud.send(malformedId, body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(allSavedChecks()).isEqualTo(before);
  }

  private int allSavedChecks() {
    return jdbc.sql("SELECT count(*) FROM fraud_check").query(Integer.class).single();
  }

  private int savedChecks() {
    return jdbc.sql("SELECT count(*) FROM fraud_check WHERE transfer_id = ?")
        .param(transferId)
        .query(Integer.class)
        .single();
  }
}
