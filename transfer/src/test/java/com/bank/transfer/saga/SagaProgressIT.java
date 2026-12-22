package com.bank.transfer.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.bank.transfer.PostgresTestConfiguration;
import com.bank.transfer.TransferClient;
import com.bank.transfer.domain.AttemptOutcome;
import com.bank.transfer.domain.SagaAttempt;
import com.bank.transfer.domain.SagaStep;
import com.bank.transfer.saga.SagaDecision.Complete;
import com.bank.transfer.saga.SagaDecision.MoveTo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Saga kaydının alınması, kilidi ve geç kalan yazımlar; işçiler kapalıdır, çağrı yapılmaz. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "saga.workers=0")
@Import(PostgresTestConfiguration.class)
class SagaProgressIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired DataSource dataSource;
  @Autowired SagaProgress progress;

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM saga_attempt").update();
    jdbc.sql("DELETE FROM saga").update();
    jdbc.sql("DELETE FROM transfer").update();
  }

  @Test
  void claimedSagaIsLeasedForThirtySeconds() {
    var id = startTransfer();

    var attempt = progress.claimNext().orElseThrow();

    assertThat(attempt).isEqualTo(new SagaAttempt(id, SagaStep.FRAUD_CHECK, 1, 1, false));
    assertThat(
            query(
                "SELECT locked_until - now() BETWEEN INTERVAL '25 seconds' AND INTERVAL '30 seconds'"
                    + " FROM saga"))
        .isEqualTo("t");
    assertThat(progress.claimNext()).isEmpty();
  }

  @Test
  void sagaIsNotClaimedBeforeItsTime() {
    startTransfer();
    jdbc.sql("UPDATE saga SET next_attempt_at = now() + INTERVAL '1 minute'").update();

    assertThat(progress.claimNext()).isEmpty();
  }

  @Test
  void finishedSagaIsNeverClaimed() {
    startTransfer();

    for (var step : List.of("DONE", "MANUAL_REVIEW")) {
      jdbc.sql("UPDATE saga SET step = ?").param(step).update();
      assertThat(progress.claimNext()).isEmpty();
    }
  }

  @Test
  void sagaLockedByAnotherTransactionIsSkippedWithoutWaiting() throws Exception {
    var locked = startTransfer();
    var free = startTransfer();
    try (var connection = dataSource.getConnection();
        var lock =
            connection.prepareStatement("SELECT 1 FROM saga WHERE transfer_id = ? FOR UPDATE")) {
      connection.setAutoCommit(false);
      lock.setObject(1, locked);
      lock.execute();
      try {
        var claimed =
            assertTimeoutPreemptively(
                Duration.ofSeconds(5), () -> List.of(progress.claimNext(), progress.claimNext()));
        assertThat(claimed.get(0)).map(SagaAttempt::transferId).contains(free);
        assertThat(claimed.get(1)).isEmpty();
      } finally {
        connection.rollback();
      }
    }
  }

  @Test
  void concurrentWorkersNeverClaimTheSameSaga() throws Exception {
    var ids = new HashSet<UUID>();
    for (int i = 0; i < 20; i++) {
      ids.add(startTransfer());
    }
    Callable<List<UUID>> claimAll =
        () -> {
          var claimed = new ArrayList<UUID>();
          for (int i = 0; i < 20; i++) {
            progress.claimNext().ifPresent(attempt -> claimed.add(attempt.transferId()));
          }
          return claimed;
        };

    var claimed = new ArrayList<UUID>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(List.of(claimAll, claimAll, claimAll, claimAll))) {
        claimed.addAll(result.get());
      }
    }

    assertThat(claimed).containsExactlyInAnyOrderElementsOf(ids);
  }

  @Test
  void recordedResultStartsTheNextAttemptAndRenewsTheLease() {
    var id = startTransfer();
    var first = progress.claimNext().orElseThrow();
    jdbc.sql("UPDATE saga SET locked_until = now() + INTERVAL '1 second'").update();

    var next = progress.record(first, AttemptOutcome.SUCCESS, new MoveTo(SagaStep.HOLD));

    assertThat(next).contains(new SagaAttempt(id, SagaStep.HOLD, 1, 1, false));
    assertThat(query("SELECT locked_until > now() + INTERVAL '25 seconds' FROM saga"))
        .isEqualTo("t");
  }

  @Test
  void lateResultOfAWorkerThatLostItsLeaseIsIgnored() {
    startTransfer();
    jdbc.sql("UPDATE saga SET step = 'CAPTURE'").update();
    var late = progress.claimNext().orElseThrow();
    expireLease();
    var current = progress.claimNext().orElseThrow();
    var before = state();

    assertThat(progress.record(late, AttemptOutcome.SUCCESS, new Complete())).isEmpty();

    assertThat(state()).isEqualTo(before).startsWith("CAPTURE PENDING").endsWith("STARTED");
    assertThat(progress.record(current, AttemptOutcome.SUCCESS, new Complete())).isPresent();
  }

  /** Sonucu yazılmamış deneme yeni bir denemeyle örtülmez; sonucunun bilinmediği görülür. */
  @Test
  void unfinishedAttemptIsHandedOverAsInterrupted() {
    startTransfer();
    var lost = progress.claimNext().orElseThrow();
    expireLease();

    var takenOver = progress.claimNext().orElseThrow();

    assertThat(takenOver)
        .isEqualTo(new SagaAttempt(lost.transferId(), SagaStep.FRAUD_CHECK, 1, 2, true));
  }

  private UUID startTransfer() {
    var response =
        new TransferClient(port)
            .create(
                UUID.randomUUID().toString(),
                "TR060006200000000000001001",
                "TR540006400000000000002001",
                "100.00");
    return UUID.fromString(response.json("/transferId"));
  }

  private void expireLease() {
    jdbc.sql("UPDATE saga SET locked_until = now() - INTERVAL '1 second'").update();
  }

  private String state() {
    return query(
        """
        SELECT s.step || ' ' || t.status || ' ' || s.version || ' ' || s.locked_until || ' '
               || a.outcome
        FROM saga s JOIN transfer t ON t.id = s.transfer_id
        JOIN saga_attempt a ON a.transfer_id = s.transfer_id
        """);
  }

  private String query(String sql) {
    return jdbc.sql(sql).query(String.class).single();
  }
}
