package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bank.account.AccountClient.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Blokenin kesinleştirilmesi ve serbest bırakılması (SPEC 5.3).
 *
 * <p>Hesapta hep başka bir havalenin 300,00'lık blokesi durur. Böylece iki kez uygulanan bir işlem
 * veritabanı kısıtına takılıp gizlenmez, bakiyede görünür.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class HoldSettlementIT {

  /** Yalnızca bu sınıf kullanır; her testten önce yeniden kurulur. */
  private static final String IBAN = "TR490006200000000000001003";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired DataSource dataSource;

  private AccountClient account;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    account = new AccountClient(port);
    jdbc.sql("DELETE FROM account WHERE iban = ?").param(IBAN).update();
    jdbc.sql("INSERT INTO account (iban, balance) VALUES (?, 1000)").param(IBAN).update();
    account.placeHold(UUID.randomUUID(), IBAN, "300.00");
  }

  /** SPEC 5.3 tablosunun 15 hücresi; RELEASED hem gerçek blokeyle hem mezar taşıyla denenir. */
  @ParameterizedTest(name = "{0} + {1} -> {2} {3}")
  @CsvSource({
    "NONE,      place,   200, HELD,                  1000.00, 400.00",
    "NONE,      capture, 404, HOLD_NOT_FOUND,        1000.00, 300.00",
    "NONE,      release, 200, RELEASED,              1000.00, 300.00",
    "HELD,      place,   200, HELD,                  1000.00, 400.00",
    "HELD,      capture, 200, CAPTURED,              900.00,  300.00",
    "HELD,      release, 200, RELEASED,              1000.00, 300.00",
    "REJECTED,  place,   422, INSUFFICIENT_FUNDS,    1000.00, 300.00",
    "REJECTED,  capture, 409, HOLD_REJECTED,         1000.00, 300.00",
    "REJECTED,  release, 200, REJECTED,              1000.00, 300.00",
    "CAPTURED,  place,   200, CAPTURED,              900.00,  300.00",
    "CAPTURED,  capture, 200, CAPTURED,              900.00,  300.00",
    "CAPTURED,  release, 409, HOLD_ALREADY_CAPTURED, 900.00,  300.00",
    "RELEASED,  place,   409, HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "RELEASED,  capture, 409, HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "RELEASED,  release, 200, RELEASED,              1000.00, 300.00",
    "TOMBSTONE, place,   409, HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "TOMBSTONE, capture, 409, HOLD_ALREADY_RELEASED, 1000.00, 300.00",
    "TOMBSTONE, release, 200, RELEASED,              1000.00, 300.00"
  })
  void ac28_everyCallIsAnsweredByTheStateOfTheHold(
      String state, String call, int status, String answer, String balance, String held) {
    var amount = state.equals("REJECTED") ? "1000.01" : "100.00";
    bringHoldTo(state, amount);

    var response =
        switch (call) {
          case "place" -> account.placeHold(transferId, IBAN, amount);
          case "capture" -> account.capture(transferId);
          case "release" -> account.release(transferId);
          default -> throw new IllegalArgumentException(call);
        };

    assertThat(response.status()).isEqualTo(status);
    assertThat(response.json(status == 200 ? "/state" : "/code")).isEqualTo(answer);
    assertBalances(balance, held);
  }

  @Test
  void ac21_ac28_repeatedCaptureTakesTheMoneyOnce() {
    account.placeHold(transferId, IBAN, "100.00");

    var first = account.capture(transferId);
    var second = account.capture(transferId);

    assertThat(first.status()).isEqualTo(200);
    assertThat(second).isEqualTo(first);
    assertBalances("900.00", "300.00");
  }

  @Test
  void ac28_repeatedReleaseFreesTheMoneyOnce() {
    account.placeHold(transferId, IBAN, "100.00");

    var first = account.release(transferId);
    var second = account.release(transferId);

    assertThat(first.status()).isEqualTo(200);
    assertThat(second).isEqualTo(first);
    assertBalances("1000.00", "300.00");
  }

  @Test
  void captureOfAnUnknownHoldLeavesNoRecord() {
    account.capture(transferId);

    assertThat(account.placeHold(transferId, IBAN, "100.00").status()).isEqualTo(200);
  }

  @Test
  void ac28_overlappingCapturesTakeTheMoneyOnce() throws Exception {
    account.placeHold(transferId, IBAN, "100.00");

    var responses =
        overlapping(() -> account.capture(transferId), () -> account.capture(transferId));

    assertThat(responses).extracting(Response::status).containsOnly(200);
    assertBalances("900.00", "300.00");
  }

  @Test
  void ac28_overlappingReleasesFreeTheMoneyOnce() throws Exception {
    account.placeHold(transferId, IBAN, "100.00");

    var responses =
        overlapping(() -> account.release(transferId), () -> account.release(transferId));

    assertThat(responses).extracting(Response::status).containsOnly(200);
    assertBalances("1000.00", "300.00");
  }

  @Test
  void overlappingCaptureAndReleaseHaveOneWinner() throws Exception {
    account.placeHold(transferId, IBAN, "100.00");

    var responses =
        overlapping(() -> account.capture(transferId), () -> account.release(transferId));

    var captured = responses.get(0).status() == 200;
    assertThat(responses.get(0).status()).isEqualTo(captured ? 200 : 409);
    assertThat(responses.get(1).status()).isEqualTo(captured ? 409 : 200);
    assertBalances(captured ? "900.00" : "1000.00", "300.00");
  }

  /** Bloke henüz commit edilmemişken gelen release kaybolmamalı. */
  @Test
  void ac31_releaseOverlappingAnUnfinishedHoldStillFreesTheMoney() throws Exception {
    var responses =
        overlapping(
            () -> account.placeHold(transferId, IBAN, "100.00"),
            () -> {
              await().until(() -> waitingForLock() == 1);
              return account.release(transferId);
            });

    assertThat(responses).extracting(Response::status).containsOnly(200);
    assertBalances("1000.00", "300.00");
  }

  @Test
  void ac31_concurrentHoldAndReleaseNeverLeaveMoneyHeld() throws Exception {
    for (int round = 0; round < 50; round++) {
      var id = UUID.randomUUID();

      var responses =
          inParallel(
              List.of(() -> account.placeHold(id, IBAN, "100.00"), () -> account.release(id)));

      assertThat(responses.get(0).status()).isIn(200, 409);
      assertThat(responses.get(1).status()).isEqualTo(200);
      assertBalances("1000.00", "300.00");
    }
  }

  /** Aynı hesabın farklı havaleleri aynı anda sonuçlanır; kilit sırası deadlock'a izin vermez. */
  @Test
  void concurrentSettlementsOfOneAccountAddUp() throws Exception {
    var calls = new ArrayList<Callable<Response>>();
    for (int i = 0; i < 20; i++) {
      var id = UUID.randomUUID();
      account.placeHold(id, IBAN, "10.00");
      calls.add(i % 2 == 0 ? () -> account.capture(id) : () -> account.release(id));
    }

    var responses = inParallel(calls);

    assertThat(responses).extracting(Response::status).containsOnly(200);
    assertBalances("900.00", "300.00");
  }

  @ParameterizedTest
  @CsvSource({"42, capture", "1-1-1-1-1, capture", "42, release", "1-1-1-1-1, release"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId, String action) {
    var before = savedHolds();

    var response = account.settle(malformedId, action);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedHolds()).isEqualTo(before);
  }

  private void bringHoldTo(String state, String amount) {
    switch (state) {
      case "NONE" -> {}
      case "HELD", "REJECTED" -> account.placeHold(transferId, IBAN, amount);
      case "CAPTURED" -> {
        account.placeHold(transferId, IBAN, amount);
        account.capture(transferId);
      }
      case "RELEASED" -> {
        account.placeHold(transferId, IBAN, amount);
        account.release(transferId);
      }
      case "TOMBSTONE" -> account.release(transferId);
      default -> throw new IllegalArgumentException(state);
    }
  }

  /**
   * İki çağrıyı kesin olarak üst üste bindirir: hesap satırını kilitler, iki çağrı da bir kilitte
   * beklemeye başlayınca bırakır.
   */
  private List<Response> overlapping(Callable<Response> first, Callable<Response> second)
      throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor();
        var connection = dataSource.getConnection();
        var lock = connection.prepareStatement("SELECT 1 FROM account WHERE iban = ? FOR UPDATE")) {
      connection.setAutoCommit(false);
      lock.setString(1, IBAN);
      lock.execute();
      List<Future<Response>> calls;
      try {
        calls = List.of(executor.submit(first), executor.submit(second));
        await().atMost(Duration.ofSeconds(5)).until(() -> waitingForLock() == 2);
      } finally {
        connection.rollback();
      }
      return List.of(calls.get(0).get(), calls.get(1).get());
    }
  }

  private int waitingForLock() {
    return jdbc.sql(
            """
            SELECT count(*) FROM pg_stat_activity
            WHERE datname = current_database() AND wait_event_type = 'Lock'
            """)
        .query(Integer.class)
        .single();
  }

  private static List<Response> inParallel(List<Callable<Response>> calls) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var responses = new ArrayList<Response>();
      for (var result : executor.invokeAll(calls)) {
        responses.add(result.get());
      }
      return responses;
    }
  }

  private void assertBalances(String balance, String held) {
    var response = account.getAccount(IBAN);
    assertThat(response.json("/balance")).isEqualTo(balance);
    assertThat(response.json("/held")).isEqualTo(held);
  }

  private int savedHolds() {
    return jdbc.sql("SELECT count(*) FROM hold").query(Integer.class).single();
  }
}
