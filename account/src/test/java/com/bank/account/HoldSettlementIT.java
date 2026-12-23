package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Aynı blokeye üst üste binen çağrılar (SPEC 5.3). Durum tablosu {@link HoldGrpcIT} içindedir.
 *
 * <p>Hesapta hep başka bir havalenin 300,00'lık blokesi durur. Böylece iki kez uygulanan bir işlem
 * veritabanı kısıtına takılıp gizlenmez, bakiyede görünür.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class HoldSettlementIT {

  /** Yalnızca bu sınıf kullanır; her testten önce yeniden kurulur. */
  private static final String IBAN = "TR490006200000000000001003";

  @LocalServerPort int httpPort;
  @LocalGrpcServerPort int grpcPort;
  @Autowired JdbcClient jdbc;
  @Autowired DataSource dataSource;

  private HoldGrpcClient holds;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    holds = new HoldGrpcClient(grpcPort);
    jdbc.sql("DELETE FROM account WHERE iban = ?").param(IBAN).update();
    jdbc.sql("INSERT INTO account (iban, balance) VALUES (?, 1000)").param(IBAN).update();
    holds.place(UUID.randomUUID(), IBAN, "300.00");
  }

  @AfterEach
  void disconnect() {
    holds.close();
  }

  @Test
  void ac28_overlappingCapturesTakeTheMoneyOnce() throws Exception {
    holds.place(transferId, IBAN, "100.00");

    var results = overlapping(() -> holds.capture(transferId), () -> holds.capture(transferId));

    assertThat(results).containsOnly("CAPTURED");
    assertBalances("900.00", "300.00");
  }

  @Test
  void ac28_overlappingReleasesFreeTheMoneyOnce() throws Exception {
    holds.place(transferId, IBAN, "100.00");

    var results = overlapping(() -> holds.release(transferId), () -> holds.release(transferId));

    assertThat(results).containsOnly("RELEASED");
    assertBalances("1000.00", "300.00");
  }

  @Test
  void overlappingCaptureAndReleaseHaveOneWinner() throws Exception {
    holds.place(transferId, IBAN, "100.00");

    var results = overlapping(() -> holds.capture(transferId), () -> holds.release(transferId));

    var captured = results.getFirst().equals("CAPTURED");
    assertThat(results)
        .isEqualTo(
            captured
                ? List.of("CAPTURED", "FAILED_PRECONDITION HOLD_ALREADY_CAPTURED")
                : List.of("FAILED_PRECONDITION HOLD_ALREADY_RELEASED", "RELEASED"));
    assertBalances(captured ? "900.00" : "1000.00", "300.00");
  }

  /** Bloke henüz commit edilmemişken gelen release kaybolmamalı. */
  @Test
  void ac31_releaseOverlappingAnUnfinishedHoldStillFreesTheMoney() throws Exception {
    var results =
        overlapping(
            () -> holds.place(transferId, IBAN, "100.00"),
            () -> {
              await().until(() -> waitingForLock() == 1);
              return holds.release(transferId);
            });

    assertThat(results).containsExactly("PLACED", "RELEASED");
    assertBalances("1000.00", "300.00");
  }

  /** Aynı hesabın farklı havaleleri aynı anda sonuçlanır; kilit sırası deadlock'a izin vermez. */
  @Test
  void concurrentSettlementsOfOneAccountAddUp() throws Exception {
    var calls = new ArrayList<Callable<String>>();
    for (int i = 0; i < 20; i++) {
      var id = UUID.randomUUID();
      holds.place(id, IBAN, "10.00");
      calls.add(i % 2 == 0 ? () -> holds.capture(id) : () -> holds.release(id));
    }

    var results = inParallel(calls);

    assertThat(results).containsOnly("CAPTURED", "RELEASED");
    assertBalances("900.00", "300.00");
  }

  /**
   * İki çağrıyı kesin olarak üst üste bindirir: hesap satırını kilitler, iki çağrı da bir kilitte
   * beklemeye başlayınca bırakır.
   */
  private List<String> overlapping(Callable<String> first, Callable<String> second)
      throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor();
        var connection = dataSource.getConnection();
        var lock = connection.prepareStatement("SELECT 1 FROM account WHERE iban = ? FOR UPDATE")) {
      connection.setAutoCommit(false);
      lock.setString(1, IBAN);
      lock.execute();
      List<Future<String>> calls;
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
    var account = new AccountClient(httpPort).getAccount(IBAN);
    assertThat(account.json("/balance")).isEqualTo(balance);
    assertThat(account.json("/held")).isEqualTo(held);
  }
}
