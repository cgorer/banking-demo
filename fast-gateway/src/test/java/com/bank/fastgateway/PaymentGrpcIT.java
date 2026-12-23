package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.grpc.reflection.v1.ServerReflectionGrpc;
import io.grpc.reflection.v1.ServerReflectionRequest;
import io.grpc.reflection.v1.ServerReflectionResponse;
import io.grpc.reflection.v1.ServiceResponse;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Ödeme ve sorgunun gRPC kanalı. Simülatör ayarı REST'ten verilir. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class PaymentGrpcIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String OTHER_RECEIVER = "TR270006400000000000002002";
  private static final String VALID_ID = "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34";
  private static final Duration PATIENCE = Duration.ofMillis(500);

  @LocalGrpcServerPort int grpcPort;
  @LocalServerPort int httpPort;
  @Autowired JdbcClient jdbc;
  @Autowired JdbcConnectionDetails database;

  private PaymentGrpcClient payments;
  private FastGatewayClient rest;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    payments = new PaymentGrpcClient(grpcPort);
    rest = new FastGatewayClient(httpPort);
  }

  @AfterEach
  void disconnect() {
    payments.close();
  }

  // --- Karar ---

  @Test
  void paymentIsAcceptedByDefaultAndFoundLater() {
    assertThat(payments.find(transferId)).isEqualTo("NOT_FOUND");
    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
    assertThat(payments.find(transferId)).isEqualTo("ACCEPTED");
  }

  @ParameterizedTest
  @CsvSource({
    "REJECT, ACCEPT,      RECEIVER_ACCOUNT_CLOSED",
    "REJECT, UNAVAILABLE, RECEIVER_ACCOUNT_CLOSED",
    "ACCEPT, REJECT,      ACCEPTED",
    "ACCEPT, UNAVAILABLE, ACCEPTED"
  })
  void ac28_ac29_decisionIsRepeatedWhateverTheModeBecomes(
      String mode, String laterMode, String decision) {
    rest.setMode(RECEIVER, mode);
    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo(decision);
    rest.setMode(RECEIVER, laterMode);

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo(decision);
    assertThat(payments.find(transferId)).isEqualTo(decision);
    assertThat(savedPayments()).isEqualTo(1);
  }

  @Test
  void ac28_concurrentCopiesStoreOnePayment() throws Exception {
    var calls =
        Collections.<Callable<String>>nCopies(
            20, () -> payments.pay(transferId, RECEIVER, "100.00"));
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(calls)) {
        assertThat(result.get()).isEqualTo("ACCEPTED");
      }
    }
    assertThat(savedPayments()).isEqualTo(1);
  }

  /** Geçiş sırasında aynı ödeme iki yoldan da gelebilir; sayaç da ortaktır. */
  @Test
  void restAndGrpcShareTheDecisionAndTheMode() {
    rest.setMode(RECEIVER, "REJECT", 1);

    assertThat(rest.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(422);

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("RECEIVER_ACCOUNT_CLOSED");
    assertThat(payments.pay(UUID.randomUUID(), RECEIVER, "100.00")).isEqualTo("ACCEPTED");
  }

  // --- Cevap vermeyen modlar ---

  @ParameterizedTest
  @CsvSource({"ACCEPT_NO_RESPONSE, ACCEPTED", "DROP_NO_RESPONSE, NOT_FOUND"})
  void ac14_ac15_queryTellsWhatHappenedToTheUnansweredPayment(String mode, String found) {
    rest.setMode(RECEIVER, mode, 1);

    assertThat(payments.payWithin(PATIENCE, transferId, RECEIVER))
        .isEqualTo(PaymentGrpcClient.NO_ANSWER);

    assertThat(payments.find(transferId)).isEqualTo(found);
    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
  }

  @Test
  void unansweredPaymentsHoldNoThread() throws Exception {
    rest.setMode(RECEIVER, "ACCEPT_NO_RESPONSE");
    var ids = new ArrayList<UUID>();
    var pending = new ArrayList<Future<String>>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var i = 0; i < 50; i++) {
        var id = UUID.randomUUID();
        ids.add(id);
        pending.add(executor.submit(() -> payments.payWithin(Duration.ofSeconds(5), id, RECEIVER)));
      }
      await()
          .atMost(Duration.ofSeconds(4))
          .untilAsserted(() -> {
            assertThat(ids).allSatisfy(id -> assertThat(saved(id)).isEqualTo(1));
            assertThat(threadsInsideTheService()).isEmpty();
          });

      assertThat(pending).as("çağrılar hâlâ cevap bekliyor").noneMatch(Future::isDone);
    }
  }

  /** Ayrı bir uygulama açar; bekleyen çağrı varken kapatır. */
  @Test
  void pendingPaymentDoesNotDelayShutdown() throws Exception {
    var application =
        new SpringApplicationBuilder(FastGatewayApplication.class)
            .run(
                "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword());
    var port =
        application.getEnvironment().getRequiredProperty("local.grpc.server.port", Integer.class);
    try (application;
        var other = new PaymentGrpcClient(port);
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      rest.setMode(RECEIVER, "ACCEPT_NO_RESPONSE");
      var pending =
          executor.submit(() -> other.payWithin(Duration.ofSeconds(20), transferId, RECEIVER));
      await().atMost(Duration.ofSeconds(5)).until(() -> saved(transferId) == 1);

      var startedAt = System.nanoTime();
      application.close();

      assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(5));
      // Servisin bilinçli hatası gibi görünmemeli; çağıran sonucu belirsiz saymalı.
      assertThat(pending.get(5, TimeUnit.SECONDS)).matches("(CANCELLED|UNAVAILABLE) \\(.*\\)");
    }
  }

  // --- Hatalar (SPEC 19.3.2) ---

  @Test
  void unavailableModeLeavesNoRecord() {
    rest.setMode(RECEIVER, "UNAVAILABLE", 1);

    assertThat(payments.pay(transferId, RECEIVER, "100.00"))
        .isEqualTo("UNAVAILABLE TEMPORARILY_UNAVAILABLE");
    assertThat(payments.find(transferId)).isEqualTo("NOT_FOUND");
    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
  }

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    payments.pay(transferId, RECEIVER, "100.00");

    var id = transferId.toString();
    assertThat(
            List.of(
                payments.pay(transferId, RECEIVER, "100.01"),
                payments.pay(transferId, OTHER_RECEIVER, "100.00"),
                payments.pay(id, OTHER_RECEIVER, RECEIVER, "100.00")))
        .containsOnly("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");
    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
  }

  @ParameterizedTest
  @CsvSource({
    "'',        TR060006200000000000001001, TR540006400000000000002001, 100.00",
    "1-1-1-1-1, TR060006200000000000001001, TR540006400000000000002001, 100.00",
    VALID_ID + ", '',                         TR540006400000000000002001, 100.00",
    VALID_ID + ", TR070006200000000000001001, TR540006400000000000002001, 100.00",
    VALID_ID + ", TR060006200000000000001001, '',                         100.00",
    VALID_ID + ", TR060006200000000000001001, TR550006400000000000002001, 100.00",
    VALID_ID + ", TR060006200000000000001001, TR540006400000000000002001, ''",
    VALID_ID + ", TR060006200000000000001001, TR540006400000000000002001, 0.00",
    VALID_ID + ", TR060006200000000000001001, TR540006400000000000002001, 100"
  })
  void invalidPaymentIsRejectedWithoutBeingStored(
      String id, String sender, String receiver, String amount) {
    var before = savedPayments();

    assertThat(payments.pay(id, sender, receiver, amount))
        .isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
    assertThat(savedPayments()).isEqualTo(before);
  }

  /** "Kayıtlı değil" cevabı ödemenin yeniden gönderilmesine yol açar; bozuk kimlik onu almamalı. */
  @ParameterizedTest
  @ValueSource(strings = {"", "42", "1-1-1-1-1"})
  void malformedTransferIdCannotBeQueried(String malformedId) {
    assertThat(payments.find(malformedId)).isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
  }

  /** Ayrıntısız hatayı çağıran belirsiz sayar; iç bilgi yalnızca loga yazılır. */
  @Test
  void unexpectedErrorIsInternalAndLeaksNothing() {
    for (var call : allCalls()) {
      assertThat(withoutThePaymentTable(call)).isEqualTo("INTERNAL (Beklenmeyen hata)");
    }
  }

  // --- Loglardaki havale kimliği ---

  @Test
  void errorLogCarriesTheTransferIdOfTheCall(CapturedOutput output) {
    payments.sendLogId(transferId.toString());

    allCalls().forEach(this::withoutThePaymentTable);

    assertThat(errorLines(output))
        .hasSize(2)
        .allSatisfy(line -> assertThat(line).contains("[" + transferId + "]"));
  }

  /** gRPC thread'leri yeniden kullanır; cevapsız kalan çağrının kimliği de geride kalmamalı. */
  @Test
  void callWithoutAnIdNeverShowsTheIdOfAnEarlierCall(CapturedOutput output) {
    payments.sendLogId(transferId.toString());
    rest.setMode(RECEIVER, "DROP_NO_RESPONSE", 1);
    payments.payWithin(PATIENCE, transferId, RECEIVER);
    for (var i = 0; i < 20; i++) {
      payments.pay(transferId, RECEIVER, "100.00");
    }

    try (var other = new PaymentGrpcClient(grpcPort)) {
      withoutThePaymentTable(() -> other.find(UUID.randomUUID()));
    }

    assertThat(errorLines(output))
        .singleElement()
        .asString()
        .contains("[-]")
        .doesNotContain(transferId.toString());
  }

  @Test
  void unreadableLogIdIsNeitherLoggedNorAffectsTheAnswer(CapturedOutput output) {
    payments.sendLogId("sahte-kimlik");

    assertThat(payments.pay(transferId, RECEIVER, "100.00")).isEqualTo("ACCEPTED");
    assertThat(output).contains(transferId.toString()).doesNotContain("sahte-kimlik");
  }

  // --- Reflection ---

  @Test
  void reflectionListsTheService() throws Exception {
    var answer = new CompletableFuture<ServerReflectionResponse>();
    var requests =
        ServerReflectionGrpc.newStub(payments.channel())
            .serverReflectionInfo(
                new StreamObserver<>() {
                  @Override
                  public void onNext(ServerReflectionResponse response) {
                    answer.complete(response);
                  }

                  @Override
                  public void onError(Throwable error) {
                    answer.completeExceptionally(error);
                  }

                  @Override
                  public void onCompleted() {}
                });
    requests.onNext(ServerReflectionRequest.newBuilder().setListServices("").build());

    assertThat(answer.get(10, TimeUnit.SECONDS).getListServicesResponse().getServiceList())
        .extracting(ServiceResponse::getName)
        .contains("bank.fastgateway.v1.PaymentService");
    requests.onCompleted();
  }

  // --- Yardımcılar ---

  private List<Supplier<String>> allCalls() {
    return List.of(
        () -> payments.pay(transferId, RECEIVER, "100.00"), () -> payments.find(transferId));
  }

  private String withoutThePaymentTable(Supplier<String> call) {
    jdbc.sql("ALTER TABLE payment RENAME TO payment_away").update();
    try {
      return call.get();
    } finally {
      jdbc.sql("ALTER TABLE payment_away RENAME TO payment").update();
    }
  }

  private static List<String> errorLines(CapturedOutput output) {
    return output.getOut().lines().filter(line -> line.contains("Beklenmeyen hata")).toList();
  }

  private static List<Thread> threadsInsideTheService() {
    return Thread.getAllStackTraces().entrySet().stream()
        .filter(thread ->
            List.of(thread.getValue()).stream()
                .anyMatch(frame -> frame.getClassName().endsWith("PaymentGrpcService")))
        .map(Map.Entry::getKey)
        .toList();
  }

  private int saved(UUID id) {
    return jdbc.sql("SELECT count(*) FROM payment WHERE transfer_id = ?")
        .param(id)
        .query(Integer.class)
        .single();
  }

  private int savedPayments() {
    return saved(transferId) + saved(UUID.fromString(VALID_ID));
  }
}
