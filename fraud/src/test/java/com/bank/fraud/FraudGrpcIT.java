package com.bank.fraud;

import static com.bank.fraud.FraudGrpcClient.APPROVED;
import static com.bank.fraud.FraudGrpcClient.failureOf;
import static com.bank.fraud.FraudGrpcClient.rejected;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Rejection;
import io.grpc.Status;
import io.grpc.reflection.v1.ServerReflectionGrpc;
import io.grpc.reflection.v1.ServerReflectionRequest;
import io.grpc.reflection.v1.ServerReflectionResponse;
import io.grpc.reflection.v1.ServiceResponse;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class FraudGrpcIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String BLACKLISTED = "TR100006400000000000009001";

  @LocalGrpcServerPort int grpcPort;
  @Autowired JdbcClient jdbc;

  private FraudGrpcClient fraud;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void connect() {
    fraud = new FraudGrpcClient(grpcPort);
  }

  @AfterEach
  void disconnect() {
    fraud.close();
  }

  // --- İş sonuçları ---

  @Test
  void ac03_limitDecidesBetweenApprovalAndRejection() {
    assertThat(fraud.check(UUID.randomUUID(), RECEIVER, "50000.00")).isEqualTo(APPROVED);
    assertThat(fraud.check(UUID.randomUUID(), RECEIVER, "50000.01"))
        .isEqualTo(rejected(Rejection.FRAUD_LIMIT_EXCEEDED));
  }

  @Test
  void ac04_blacklistedReceiverIsRejected() {
    assertThat(fraud.check(transferId, BLACKLISTED, "100.00"))
        .isEqualTo(rejected(Rejection.FRAUD_BLACKLISTED));
  }

  @Test
  void limitIsReportedWhenReceiverIsAlsoBlacklisted() {
    assertThat(fraud.check(transferId, BLACKLISTED, "50000.01"))
        .isEqualTo(rejected(Rejection.FRAUD_LIMIT_EXCEEDED));
  }

  @Test
  void ac28_repeatedCallReturnsTheSameRejection() {
    var first = fraud.check(transferId, RECEIVER, "50000.01");

    assertThat(fraud.check(transferId, RECEIVER, "50000.01")).isEqualTo(first);
    assertThat(savedChecks()).isEqualTo(1);
  }

  @Test
  void ac28_concurrentIdenticalCallsStoreOneDecision() throws Exception {
    Callable<CheckTransferResponse> call = () -> fraud.check(transferId, RECEIVER, "100.00");
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList())) {
        assertThat(result.get()).isEqualTo(APPROVED);
      }
    }
    assertThat(savedChecks()).isEqualTo(1);
  }

  @Test
  void ac28_storedApprovalSurvivesLaterBlacklisting() {
    var receiver = "TR270006400000000000002002";
    fraud.check(transferId, receiver, "100.00");
    jdbc.sql("INSERT INTO blacklist (iban) VALUES (?)").param(receiver).update();
    try {
      assertThat(fraud.check(transferId, receiver, "100.00")).isEqualTo(APPROVED);
    } finally {
      jdbc.sql("DELETE FROM blacklist WHERE iban = ?").param(receiver).update();
    }
  }

  // --- Hatalar (SPEC 19.3.2) ---

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    fraud.check(transferId, RECEIVER, "100.00");

    var failure = failureOf(() -> fraud.check(transferId, RECEIVER, "50000.01"));

    assertThat(failure).matches(f -> f.is(Status.Code.FAILED_PRECONDITION, "IDEMPOTENCY_CONFLICT"));
    assertThat(fraud.check(transferId, RECEIVER, "100.00")).isEqualTo(APPROVED);
  }

  @ParameterizedTest
  @CsvSource({
    "'', TR540006400000000000002001, 100.00",
    "42, TR540006400000000000002001, 100.00",
    "1-1-1-1-1, TR540006400000000000002001, 100.00",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, '', 100.00",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, TR550006400000000000002001, 100.00",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, TR540006400000000000002001, ''",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, TR540006400000000000002001, 0.00",
    "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34, TR540006400000000000002001, 100.00",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, TR540006400000000000002001, 100.001",
    "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34, TR540006400000000000002001, 100"
  })
  void invalidRequestIsRejectedWithoutBeingStored(String id, String iban, String amount) {
    var before = allSavedChecks();

    var failure = failureOf(() -> fraud.check(id, iban, amount));

    assertThat(failure).matches(f -> f.is(Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST"));
    assertThat(allSavedChecks()).isEqualTo(before);
  }

  /** Ayrıntısız hatayı çağıran belirsiz sayar; iç bilgi yalnızca loga yazılır. */
  @Test
  void unexpectedErrorIsInternalAndLeaksNothing() {
    var failure = failUnexpectedly(() -> fraud.check(transferId, RECEIVER, "100.00"));

    assertThat(failure)
        .isEqualTo(new FraudGrpcClient.Failure(Status.Code.INTERNAL, "", "", "Beklenmeyen hata"));
  }

  // --- Loglardaki havale kimliği ---

  /** Hata satırını iş kodu değil, hatayı çeviren sınıf yazar; kimlik onda da olmalıdır. */
  @Test
  void errorLogCarriesTheTransferIdOfTheCall(CapturedOutput output) {
    failUnexpectedly(() -> fraud.checkWithLogId(id(), transferId, RECEIVER, "100.00"));

    assertThat(errorLines(output)).singleElement().asString().contains("[" + id() + "]");
  }

  /** gRPC thread'leri yeniden kullanır; önceki havalenin kimliği sonrakinin loguna yazılmamalı. */
  @Test
  void callWithoutAnIdNeverShowsTheIdOfAnEarlierCall(CapturedOutput output) {
    for (var i = 0; i < 20; i++) {
      fraud.checkWithLogId(id(), transferId, RECEIVER, "100.00");
    }

    failUnexpectedly(() -> fraud.check(UUID.randomUUID(), RECEIVER, "100.00"));

    assertThat(errorLines(output)).singleElement().asString().doesNotContain(id());
  }

  @Test
  void unreadableLogIdIsNeitherLoggedNorAffectsTheAnswer(CapturedOutput output) {
    assertThat(fraud.checkWithLogId("sahte-kimlik", transferId, RECEIVER, "50000.01"))
        .isEqualTo(rejected(Rejection.FRAUD_LIMIT_EXCEEDED));
    assertThat(savedChecks()).isEqualTo(1);
    assertThat(output).contains(id()).doesNotContain("sahte-kimlik");
  }

  // --- Reflection ---

  @Test
  void reflectionListsTheService() throws Exception {
    var answer = new CompletableFuture<ServerReflectionResponse>();
    var requests =
        ServerReflectionGrpc.newStub(fraud.channel())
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
        .contains("bank.fraud.v1.FraudService");
    requests.onCompleted();
  }

  private FraudGrpcClient.Failure failUnexpectedly(Runnable call) {
    jdbc.sql("ALTER TABLE fraud_check RENAME TO fraud_check_away").update();
    try {
      return failureOf(call);
    } finally {
      jdbc.sql("ALTER TABLE fraud_check_away RENAME TO fraud_check").update();
    }
  }

  private String id() {
    return transferId.toString();
  }

  private static List<String> errorLines(CapturedOutput output) {
    return output.getOut().lines().filter(line -> line.contains("Beklenmeyen hata")).toList();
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
