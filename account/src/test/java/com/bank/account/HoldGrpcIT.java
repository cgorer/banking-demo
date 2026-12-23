package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.reflection.v1.ServerReflectionGrpc;
import io.grpc.reflection.v1.ServerReflectionRequest;
import io.grpc.reflection.v1.ServerReflectionResponse;
import io.grpc.reflection.v1.ServiceResponse;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Bloke işlemlerinin gRPC kanalı.
 *
 * <p>Hesapta hep başka bir havalenin 300,00'lık blokesi durur. Böylece iki kez uygulanan bir işlem
 * veritabanı kısıtına takılıp gizlenmez, bakiyede görünür.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class HoldGrpcIT {

  /** Yalnızca bu sınıf kullanır; her testten önce yeniden kurulur. */
  private static final String IBAN = "TR920006200000000000001005";

  private static final String UNKNOWN_IBAN = "TR540006400000000000002001";
  private static final String VALID_ID = "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34";

  @LocalGrpcServerPort int grpcPort;
  @LocalServerPort int httpPort;
  @Autowired JdbcClient jdbc;

  private HoldGrpcClient holds;
  private AccountClient rest;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    holds = new HoldGrpcClient(grpcPort);
    rest = new AccountClient(httpPort);
    jdbc.sql("DELETE FROM account WHERE iban = ?").param(IBAN).update();
    jdbc.sql("INSERT INTO account (iban, balance) VALUES (?, 1000)").param(IBAN).update();
    holds.place(UUID.randomUUID(), IBAN, "300.00");
  }

  @AfterEach
  void disconnect() {
    holds.close();
  }

  // --- Durum tablosu ---

  /** SPEC 5.3 tablosunun 15 hücresi; RELEASED hem gerçek blokeyle hem mezar taşıyla denenir. */
  @ParameterizedTest(name = "{0} + {1} -> {2}")
  @CsvSource({
    "NONE,      place,   PLACED,                                    1000.00, 400.00",
    "NONE,      capture, NOT_FOUND HOLD_NOT_FOUND,                  1000.00, 300.00",
    "NONE,      release, RELEASED,                                  1000.00, 300.00",
    "HELD,      place,   PLACED,                                    1000.00, 400.00",
    "HELD,      capture, CAPTURED,                                  900.00,  300.00",
    "HELD,      release, RELEASED,                                  1000.00, 300.00",
    "REJECTED,  place,   INSUFFICIENT_FUNDS,                        1000.00, 300.00",
    "REJECTED,  capture, FAILED_PRECONDITION HOLD_REJECTED,         1000.00, 300.00",
    "REJECTED,  release, RELEASED,                                  1000.00, 300.00",
    "CAPTURED,  place,   PLACED,                                    900.00,  300.00",
    "CAPTURED,  capture, CAPTURED,                                  900.00,  300.00",
    "CAPTURED,  release, FAILED_PRECONDITION HOLD_ALREADY_CAPTURED, 900.00,  300.00",
    "RELEASED,  place,   FAILED_PRECONDITION HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "RELEASED,  capture, FAILED_PRECONDITION HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "RELEASED,  release, RELEASED,                                  1000.00, 300.00",
    "TOMBSTONE, place,   FAILED_PRECONDITION HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "TOMBSTONE, capture, FAILED_PRECONDITION HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "TOMBSTONE, release, RELEASED,                                  1000.00, 300.00"
  })
  void ac28_ac30_everyCallIsAnsweredByTheStateOfTheHold(
      String state, String call, String answer, String balance, String held) {
    var amount = state.equals("REJECTED") ? "1000.01" : "100.00";
    bringHoldTo(state, amount);

    var result =
        switch (call) {
          case "place" -> holds.place(transferId, IBAN, amount);
          case "capture" -> holds.capture(transferId);
          case "release" -> holds.release(transferId);
          default -> throw new IllegalArgumentException(call);
        };

    assertThat(result).isEqualTo(answer);
    assertBalances(balance, held);
  }

  @Test
  void ac06_unknownAccountIsRejected() {
    assertThat(holds.place(transferId, UNKNOWN_IBAN, "100.00")).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  @Test
  void ac29_rejectionSurvivesALaterDeposit() {
    assertThat(holds.place(transferId, IBAN, "700.01")).isEqualTo("INSUFFICIENT_FUNDS");
    jdbc.sql("UPDATE account SET balance = 5000 WHERE iban = ?").param(IBAN).update();

    assertThat(holds.place(transferId, IBAN, "700.01")).isEqualTo("INSUFFICIENT_FUNDS");
    assertBalances("5000.00", "300.00");
  }

  @Test
  void ac29_rejectionSurvivesALaterOpeningOfTheAccount() {
    holds.place(transferId, UNKNOWN_IBAN, "100.00");
    jdbc.sql("INSERT INTO account (iban, balance) VALUES (?, 1000)").param(UNKNOWN_IBAN).update();
    try {
      assertThat(holds.place(transferId, UNKNOWN_IBAN, "100.00")).isEqualTo("ACCOUNT_NOT_FOUND");
    } finally {
      jdbc.sql("DELETE FROM account WHERE iban = ?").param(UNKNOWN_IBAN).update();
    }
  }

  @Test
  void theWholeAvailableBalanceCanBeHeld() {
    assertThat(holds.place(transferId, IBAN, "700.00")).isEqualTo("PLACED");
    assertBalances("1000.00", "1000.00");
  }

  @Test
  void releasedHoldIsNeverPlacedAgainWhateverTheContent() {
    holds.place(transferId, IBAN, "100.00");
    holds.release(transferId);

    assertThat(holds.place(transferId, IBAN, "200.00"))
        .isEqualTo("FAILED_PRECONDITION HOLD_ALREADY_RELEASED");
    assertBalances("1000.00", "300.00");
  }

  @Test
  void captureOfAnUnknownHoldLeavesNoRecord() {
    holds.capture(transferId);

    assertThat(holds.place(transferId, IBAN, "100.00")).isEqualTo("PLACED");
  }

  // --- Eş zamanlı çağrılar ---

  @Test
  void ac28_concurrentIdenticalCallsApplyOnce() throws Exception {
    assertThat(inParallel(20, () -> holds.place(transferId, IBAN, "100.00")))
        .containsOnly("PLACED");
    assertBalances("1000.00", "400.00");

    assertThat(inParallel(20, () -> holds.capture(transferId))).containsOnly("CAPTURED");
    assertBalances("900.00", "300.00");
  }

  @Test
  void ac28_concurrentReleasesFreeTheMoneyOnce() throws Exception {
    holds.place(transferId, IBAN, "100.00");

    assertThat(inParallel(20, () -> holds.release(transferId))).containsOnly("RELEASED");
    assertBalances("1000.00", "300.00");
  }

  @Test
  void ac31_concurrentHoldAndReleaseNeverLeaveMoneyHeld() throws Exception {
    for (int round = 0; round < 50; round++) {
      var id = UUID.randomUUID();

      var results =
          inParallel(List.of(() -> holds.place(id, IBAN, "100.00"), () -> holds.release(id)));

      assertThat(results.get(0)).isIn("PLACED", "FAILED_PRECONDITION HOLD_ALREADY_RELEASED");
      assertThat(results.get(1)).isEqualTo("RELEASED");
      assertBalances("1000.00", "300.00");
    }
  }

  @Test
  void ac32_concurrentHoldsNeverExceedTheBalance() throws Exception {
    var results = inParallel(20, () -> holds.place(UUID.randomUUID(), IBAN, "100.00"));

    assertThat(results).filteredOn("PLACED"::equals).hasSize(7);
    assertThat(results).filteredOn("INSUFFICIENT_FUNDS"::equals).hasSize(13);
    assertBalances("1000.00", "1000.00");
  }

  // --- Hatalar (SPEC 19.3.2) ---

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    holds.place(transferId, IBAN, "100.00");

    assertThat(holds.place(transferId, IBAN, "200.00"))
        .isEqualTo("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");
    assertThat(holds.place(transferId, UNKNOWN_IBAN, "100.00"))
        .isEqualTo("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");
    assertThat(holds.place(transferId, IBAN, "100.00")).isEqualTo("PLACED");
    assertBalances("1000.00", "400.00");
  }

  @ParameterizedTest
  @CsvSource({
    "'',                 TR920006200000000000001005, 100.00",
    "42,                 TR920006200000000000001005, 100.00",
    "1-1-1-1-1,          TR920006200000000000001005, 100.00",
    VALID_ID + ", '',                         100.00",
    VALID_ID + ", TR340006100519786457841326, 100.00",
    VALID_ID + ", TR920006200000000000001005, ''",
    VALID_ID + ", TR920006200000000000001005, 0.00",
    VALID_ID + ", TR920006200000000000001005, -1.00",
    "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34, TR920006200000000000001005, 100.00",
    VALID_ID + ", TR920006200000000000001005, 100.001",
    VALID_ID + ", TR920006200000000000001005, 100"
  })
  void invalidHoldIsRejectedWithoutBeingStored(String id, String iban, String amount) {
    var before = savedHolds();

    assertThat(holds.place(id, iban, amount)).isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
    assertThat(savedHolds()).isEqualTo(before);
  }

  /** Release bilinmeyen kimliğe kayıt açar; bozuk kimlik başka bir havaleyi kapatmamalı. */
  @ParameterizedTest
  @ValueSource(strings = {"", "42", "1-1-1-1-1"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId) {
    var before = savedHolds();

    assertThat(holds.capture(malformedId)).isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
    assertThat(holds.release(malformedId)).isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
    assertThat(savedHolds()).isEqualTo(before);
  }

  /** Ayrıntısız hatayı çağıran belirsiz sayar; iç bilgi yalnızca loga yazılır. */
  @Test
  void unexpectedErrorIsInternalAndLeaksNothing() {
    for (var call : allCalls()) {
      assertThat(withoutTheHoldTable(call)).isEqualTo("INTERNAL (Beklenmeyen hata)");
    }
  }

  // --- Loglardaki havale kimliği ---

  /** Hata satırını iş kodu değil, hatayı çeviren sınıf yazar; kimlik onda da olmalıdır. */
  @Test
  void errorLogCarriesTheTransferIdOfTheCall(CapturedOutput output) {
    holds.sendLogId(transferId.toString());

    allCalls().forEach(this::withoutTheHoldTable);

    assertThat(errorLines(output))
        .hasSize(3)
        .allSatisfy(line -> assertThat(line).contains("[" + transferId + "]"));
  }

  /** gRPC thread'leri yeniden kullanır; önceki havalenin kimliği sonrakinin loguna yazılmamalı. */
  @Test
  void callWithoutAnIdNeverShowsTheIdOfAnEarlierCall(CapturedOutput output) {
    holds.sendLogId(transferId.toString());
    for (var i = 0; i < 20; i++) {
      holds.place(transferId, IBAN, "100.00");
    }

    try (var other = new HoldGrpcClient(grpcPort)) {
      withoutTheHoldTable(() -> other.capture(UUID.randomUUID()));
    }

    assertThat(errorLines(output))
        .singleElement()
        .asString()
        .contains("[-]")
        .doesNotContain(transferId.toString());
  }

  @Test
  void unreadableLogIdIsNeitherLoggedNorAffectsTheAnswer(CapturedOutput output) {
    holds.sendLogId("sahte-kimlik");

    assertThat(holds.place(transferId, IBAN, "100.00")).isEqualTo("PLACED");
    assertThat(output).contains(transferId.toString()).doesNotContain("sahte-kimlik");
  }

  // --- Reflection ---

  @Test
  void reflectionListsTheService() throws Exception {
    var answer = new CompletableFuture<ServerReflectionResponse>();
    var requests =
        ServerReflectionGrpc.newStub(holds.channel())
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
        .contains("bank.account.v1.HoldService");
    requests.onCompleted();
  }

  // --- Yardımcılar ---

  private void bringHoldTo(String state, String amount) {
    switch (state) {
      case "NONE" -> {}
      case "HELD", "REJECTED" -> holds.place(transferId, IBAN, amount);
      case "CAPTURED" -> {
        holds.place(transferId, IBAN, amount);
        holds.capture(transferId);
      }
      case "RELEASED" -> {
        holds.place(transferId, IBAN, amount);
        holds.release(transferId);
      }
      case "TOMBSTONE" -> holds.release(transferId);
      default -> throw new IllegalArgumentException(state);
    }
  }

  private List<Supplier<String>> allCalls() {
    return List.of(
        () -> holds.place(transferId, IBAN, "100.00"),
        () -> holds.capture(transferId),
        () -> holds.release(transferId));
  }

  private String withoutTheHoldTable(Supplier<String> call) {
    jdbc.sql("ALTER TABLE hold RENAME TO hold_away").update();
    try {
      return call.get();
    } finally {
      jdbc.sql("ALTER TABLE hold_away RENAME TO hold").update();
    }
  }

  private static List<String> errorLines(CapturedOutput output) {
    return output.getOut().lines().filter(line -> line.contains("Beklenmeyen hata")).toList();
  }

  private static List<String> inParallel(int times, Callable<String> call) throws Exception {
    return inParallel(Stream.generate(() -> call).limit(times).toList());
  }

  private static List<String> inParallel(List<Callable<String>> calls) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = new ArrayList<String>();
      for (var result : executor.invokeAll(calls)) {
        results.add(result.get());
      }
      return results;
    }
  }

  private void assertBalances(String balance, String held) {
    var response = rest.getAccount(IBAN);
    assertThat(response.json("/balance")).isEqualTo(balance);
    assertThat(response.json("/held")).isEqualTo(held);
  }

  private int savedHolds() {
    return jdbc.sql("SELECT count(*) FROM hold").query(Integer.class).single();
  }
}
