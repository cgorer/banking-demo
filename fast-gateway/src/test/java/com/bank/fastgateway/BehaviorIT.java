package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Simülatörün ayarı: hangi alıcıya, kaç ödeme boyunca (SPEC 7). Ayar REST, ödeme gRPC iledir. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class BehaviorIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String OTHER_RECEIVER = "TR270006400000000000002002";

  private static final String REJECTED = "RECEIVER_ACCOUNT_CLOSED";

  @LocalServerPort int httpPort;
  @LocalGrpcServerPort int grpcPort;
  @Autowired JdbcClient jdbc;

  private FastGatewayClient fastGateway;
  private PaymentGrpcClient payments;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    fastGateway = new FastGatewayClient(httpPort);
    payments = new PaymentGrpcClient(grpcPort);
  }

  @AfterEach
  void disconnect() {
    payments.close();
  }

  @Test
  void behaviorAppliesOnlyToItsReceiver() {
    fastGateway.setMode(OTHER_RECEIVER, "REJECT");

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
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

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
  }

  @ParameterizedTest
  @CsvSource({
    "REJECT, RECEIVER_ACCOUNT_CLOSED",
    "UNAVAILABLE, UNAVAILABLE TEMPORARILY_UNAVAILABLE"
  })
  void modeReturnsToAcceptAfterTheGivenNumberOfPayments(String mode, String answer) {
    fastGateway.setMode(RECEIVER, mode, 2);

    assertThat(payNew()).isEqualTo(answer);
    assertThat(payNew()).isEqualTo(answer);
    assertThat(payNew()).isEqualTo("ACCEPTED");
  }

  @Test
  void repeatedAndConflictingPaymentsDoNotUseUpTheMode() {
    payments.pay(transferId, RECEIVER, "100.00");
    fastGateway.setMode(RECEIVER, "REJECT", 1);

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
    assertThat(payments.pay(transferId, RECEIVER, "100.01"))
        .isEqualTo("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");

    assertThat(payNew()).isEqualTo(REJECTED);
  }

  @Test
  void settingTheModeAgainRestartsTheCount() {
    fastGateway.setMode(RECEIVER, "REJECT", 1);
    payNew();
    fastGateway.setMode(RECEIVER, "REJECT", 1);

    assertThat(payNew()).isEqualTo(REJECTED);
    assertThat(payNew()).isEqualTo("ACCEPTED");
  }

  @Test
  void concurrentPaymentsUseTheModeExactlyTheGivenNumberOfTimes() throws Exception {
    fastGateway.setMode(RECEIVER, "REJECT", 7);

    var answers = concurrently(20, this::payNew);

    assertThat(answers).filteredOn(REJECTED::equals).hasSize(7);
    assertThat(answers).filteredOn("ACCEPTED"::equals).hasSize(13);
  }

  @Test
  void concurrentCopiesOfOnePaymentUseTheModeOnce() throws Exception {
    fastGateway.setMode(RECEIVER, "REJECT", 2);

    var answers = concurrently(20, () -> payments.pay(transferId, RECEIVER, "100.00"));

    assertThat(answers).containsOnly(REJECTED);
    assertThat(payNew()).isEqualTo(REJECTED);
    assertThat(payNew()).isEqualTo("ACCEPTED");
  }

  private String payNew() {
    return payments.pay(UUID.randomUUID(), RECEIVER, "100.00");
  }

  private static List<String> concurrently(int count, Callable<String> call) throws Exception {
    var answers = new ArrayList<String>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(Collections.nCopies(count, call))) {
        answers.add(result.get());
      }
    }
    return answers;
  }
}
