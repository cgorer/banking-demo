package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class PaymentIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String OTHER_RECEIVER = "TR270006400000000000002002";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  private FastGatewayClient fastGateway;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    fastGateway = new FastGatewayClient(port);
  }

  @Test
  void acceptsPaymentByDefault() {
    var response = fastGateway.pay(transferId, RECEIVER, "100.00");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/transferId")).isEqualTo(transferId.toString());
    assertThat(response.json("/status")).isEqualTo("ACCEPTED");
    assertThat(fastGateway.find(transferId.toString())).isEqualTo(response);
  }

  @Test
  void rejectModeRejectsPayment() {
    assertThat(fastGateway.setMode(RECEIVER, "REJECT").status()).isEqualTo(204);

    var response = fastGateway.pay(transferId, RECEIVER, "100.00");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.json("/code")).isEqualTo("RECEIVER_ACCOUNT_CLOSED");
    var found = fastGateway.find(transferId.toString());
    assertThat(found.status()).isEqualTo(200);
    assertThat(found.json("/status")).isEqualTo("REJECTED");
    assertThat(found.json("/rejectionCode")).isEqualTo("RECEIVER_ACCOUNT_CLOSED");
  }

  @Test
  void behaviorAppliesOnlyToItsReceiver() {
    fastGateway.setMode(OTHER_RECEIVER, "REJECT");

    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
  }

  @Test
  void unavailableModeLeavesNoRecord() {
    fastGateway.setMode(RECEIVER, "UNAVAILABLE");

    var response = fastGateway.pay(transferId, RECEIVER, "100.00");

    assertThat(response.status()).isEqualTo(503);
    assertThat(response.json("/code")).isEqualTo("TEMPORARILY_UNAVAILABLE");
    assertThat(savedPayments()).isZero();
    assertThat(fastGateway.find(transferId.toString()).status()).isEqualTo(404);

    fastGateway.setMode(RECEIVER, "ACCEPT");
    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
  }

  @Test
  void unknownPaymentIsNotFound() {
    var response = fastGateway.find(transferId.toString());

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.json("/code")).isEqualTo("PAYMENT_NOT_FOUND");
  }

  @ParameterizedTest
  @ValueSource(strings = {"REJECT", "UNAVAILABLE"})
  void ac28_acceptedPaymentStaysAcceptedAfterModeChange(String laterMode) {
    var first = fastGateway.pay(transferId, RECEIVER, "100.00");
    fastGateway.setMode(RECEIVER, laterMode);

    var second = fastGateway.pay(transferId, RECEIVER, "100.00");

    assertThat(first.status()).isEqualTo(200);
    assertThat(second).isEqualTo(first);
    assertThat(savedPayments()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ACCEPT", "UNAVAILABLE"})
  void ac29_rejectedPaymentIsNeverAcceptedLater(String laterMode) {
    fastGateway.setMode(RECEIVER, "REJECT");
    var first = fastGateway.pay(transferId, RECEIVER, "100.00");
    fastGateway.setMode(RECEIVER, laterMode);

    var second = fastGateway.pay(transferId, RECEIVER, "100.00");

    assertThat(first.status()).isEqualTo(422);
    assertThat(second).isEqualTo(first);
    assertThat(fastGateway.find(transferId.toString()).json("/status")).isEqualTo("REJECTED");
  }

  @Test
  void ac28_concurrentIdenticalCallsStoreOnePayment() throws Exception {
    Callable<FastGatewayClient.Response> call =
        () -> fastGateway.pay(transferId, RECEIVER, "100.00");
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList());

      for (var result : results) {
        assertThat(result.get().status()).isEqualTo(200);
      }
    }
    assertThat(savedPayments()).isEqualTo(1);
  }

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    var first = fastGateway.pay(transferId, RECEIVER, "100.00");

    var otherAmount = fastGateway.pay(transferId, RECEIVER, "100.01");
    var otherReceiver = fastGateway.pay(transferId, OTHER_RECEIVER, "100.00");
    var otherSender =
        fastGateway.pay(transferId.toString(), body(OTHER_RECEIVER, RECEIVER, "\"100.00\""));

    for (var conflict :
        new FastGatewayClient.Response[] {otherAmount, otherReceiver, otherSender}) {
      assertThat(conflict.status()).isEqualTo(409);
      assertThat(conflict.json("/code")).isEqualTo("IDEMPOTENCY_CONFLICT");
    }
    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00")).isEqualTo(first);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "not json",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\","
            + "\"receiverIban\":\"TR540006400000000000002001\"}",
        "{\"senderIban\":\"TR070006200000000000001001\","
            + "\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\","
            + "\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"0.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\","
            + "\"receiverIban\":\"TR540006400000000000002001\",\"amount\":100.25}"
      })
  void invalidPaymentIsRejectedWithoutBeingStored(String body) {
    var response = fastGateway.pay(transferId.toString(), body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedPayments()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1", "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId) {
    var before = allSavedPayments();

    var sent = fastGateway.pay(malformedId, body(FastGatewayClient.SENDER, RECEIVER, "\"1.00\""));
    var found = fastGateway.find(malformedId);

    assertThat(sent.status()).isEqualTo(400);
    assertThat(found.status()).isEqualTo(400);
    assertThat(allSavedPayments()).isEqualTo(before);
  }

  @Test
  void behaviorRequiresAValidIban() {
    var response = fastGateway.setMode("TR550006400000000000002001", "REJECT");

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"mode\":\"NOPE\"}",
        "{\"mode\":1}",
        "{\"mode\":\"REJECT\",\"times\":0}",
        "{\"mode\":\"REJECT\",\"times\":-1}",
        "{\"mode\":\"REJECT\",\"times\":1.5}",
        "{\"mode\":\"REJECT\",\"times\":\"x\"}"
      })
  void invalidBehaviorIsRejectedAndNotApplied(String body) {
    assertThat(fastGateway.setBehavior(RECEIVER, body).status()).isEqualTo(400);

    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
  }

  @ParameterizedTest
  @CsvSource({"REJECT,422", "UNAVAILABLE,503"})
  void modeReturnsToAcceptAfterTheGivenNumberOfPayments(String mode, int status) {
    fastGateway.setMode(RECEIVER, mode, 2);

    assertThat(payNew().status()).isEqualTo(status);
    assertThat(payNew().status()).isEqualTo(status);
    assertThat(payNew().status()).isEqualTo(200);
  }

  @Test
  void repeatedAndConflictingPaymentsDoNotUseUpTheMode() {
    fastGateway.pay(transferId, RECEIVER, "100.00");
    fastGateway.setMode(RECEIVER, "REJECT", 1);

    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
    assertThat(fastGateway.pay(transferId, RECEIVER, "100.01").status()).isEqualTo(409);

    assertThat(payNew().status()).isEqualTo(422);
  }

  @Test
  void settingTheModeAgainRestartsTheCount() {
    fastGateway.setMode(RECEIVER, "REJECT", 1);
    payNew();
    fastGateway.setMode(RECEIVER, "REJECT", 1);

    assertThat(payNew().status()).isEqualTo(422);
    assertThat(payNew().status()).isEqualTo(200);
  }

  @Test
  void concurrentPaymentsUseTheModeExactlyTheGivenNumberOfTimes() throws Exception {
    fastGateway.setMode(RECEIVER, "REJECT", 7);

    var statuses = concurrently(20, this::payNew);

    assertThat(statuses).filteredOn(status -> status == 422).hasSize(7);
    assertThat(statuses).filteredOn(status -> status == 200).hasSize(13);
  }

  @Test
  void concurrentCopiesOfOnePaymentUseTheModeOnce() throws Exception {
    fastGateway.setMode(RECEIVER, "REJECT", 2);

    var statuses = concurrently(20, () -> fastGateway.pay(transferId, RECEIVER, "100.00"));

    assertThat(statuses).containsOnly(422);
    assertThat(payNew().status()).isEqualTo(422);
    assertThat(payNew().status()).isEqualTo(200);
  }

  private FastGatewayClient.Response payNew() {
    return fastGateway.pay(UUID.randomUUID(), RECEIVER, "100.00");
  }

  private static List<Integer> concurrently(int count, Callable<FastGatewayClient.Response> call)
      throws Exception {
    var statuses = new ArrayList<Integer>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(Collections.nCopies(count, call))) {
        statuses.add(result.get().status());
      }
    }
    return statuses;
  }

  private static String body(String sender, String receiver, String amount) {
    return "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":%s}"
        .formatted(sender, receiver, amount);
  }

  private int savedPayments() {
    return jdbc.sql("SELECT count(*) FROM payment WHERE transfer_id = ?")
        .param(transferId)
        .query(Integer.class)
        .single();
  }

  private int allSavedPayments() {
    return jdbc.sql("SELECT count(*) FROM payment").query(Integer.class).single();
  }
}
