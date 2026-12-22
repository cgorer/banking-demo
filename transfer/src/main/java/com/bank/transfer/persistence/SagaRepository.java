package com.bank.transfer.persistence;

import com.bank.transfer.domain.AttemptOutcome;
import com.bank.transfer.domain.SagaAttempt;
import com.bank.transfer.domain.SagaStep;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Kilit ve bekleme süreleri veritabanı saatiyle hesaplanır; örneklerin saatleri farklı olabilir.
 */
@Repository
public class SagaRepository {

  private final JdbcClient jdbc;

  SagaRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param version bu işçinin numarası; sonraki her yazım bununla yapılır
   */
  public record ClaimedSaga(UUID transferId, SagaStep step, long version) {}

  /** Saga'yı ilk adımda ve hemen işlenmeye hazır olarak yazar. */
  public void start(UUID transferId) {
    jdbc.sql("INSERT INTO saga (transfer_id, step) VALUES (:transferId, 'FRAUD_CHECK')")
        .param("transferId", transferId)
        .update();
  }

  /** Zamanı gelmiş ve kilitli olmayan en eski saga'yı alır; başka işçinin aldığını beklemez. */
  public Optional<ClaimedSaga> claimNext(Duration lease) {
    return jdbc.sql(
            """
            UPDATE saga
            SET version = version + 1, locked_until = now() + :leaseMillis * INTERVAL '1 millisecond'
            WHERE transfer_id = (
                SELECT transfer_id FROM saga
                WHERE step NOT IN ('DONE', 'MANUAL_REVIEW')
                  AND next_attempt_at <= now()
                  AND (locked_until IS NULL OR locked_until <= now())
                ORDER BY next_attempt_at
                LIMIT 1
                FOR UPDATE SKIP LOCKED)
            RETURNING transfer_id, step, version
            """)
        .param("leaseMillis", lease.toMillis())
        .query((row, number) ->
            new ClaimedSaga(
                row.getObject("transfer_id", UUID.class),
                SagaStep.valueOf(row.getString("step")),
                row.getLong("version")))
        .optional();
  }

  /** Önceki işçinin sonucunu yazamadığı deneme. */
  public Optional<SagaAttempt> findInterrupted(ClaimedSaga saga) {
    return jdbc.sql(
            """
            SELECT attempt_no FROM saga_attempt
            WHERE transfer_id = :transferId AND step = :step AND outcome = 'STARTED'
            """)
        .param("transferId", saga.transferId())
        .param("step", saga.step().name())
        .query(Integer.class)
        .optional()
        .map(number ->
            new SagaAttempt(saga.transferId(), saga.step(), number, saga.version(), true));
  }

  public SagaAttempt startAttempt(ClaimedSaga saga) {
    var number =
        jdbc.sql(
                """
                UPDATE saga SET attempt_count = attempt_count + 1
                WHERE transfer_id = :transferId
                RETURNING attempt_count
                """)
            .param("transferId", saga.transferId())
            .query(Integer.class)
            .single();
    jdbc.sql(
            """
            INSERT INTO saga_attempt (transfer_id, step, attempt_no)
            VALUES (:transferId, :step, :number)
            """)
        .param("transferId", saga.transferId())
        .param("step", saga.step().name())
        .param("number", number)
        .update();
    return new SagaAttempt(saga.transferId(), saga.step(), number, saga.version(), false);
  }

  public void finishAttempt(SagaAttempt attempt, AttemptOutcome outcome) {
    jdbc.sql(
            """
            UPDATE saga_attempt SET outcome = :outcome, finished_at = now()
            WHERE transfer_id = :transferId AND step = :step AND attempt_no = :number
            """)
        .param("outcome", outcome.name())
        .param("transferId", attempt.transferId())
        .param("step", attempt.step().name())
        .param("number", attempt.number())
        .update();
  }

  /**
   * Saga'yı yeni adıma geçirir ve kilidi yeniler.
   *
   * @return saga bu arada başka bir işçiye geçtiyse {@code false}; o zaman hiçbir şey yazılmaz
   */
  public boolean moveTo(SagaStep step, SagaAttempt attempt, Duration lease) {
    return jdbc.sql(
                """
                UPDATE saga
                SET step = :step, attempt_count = 0, next_attempt_at = now(),
                    locked_until = now() + :leaseMillis * INTERVAL '1 millisecond',
                    attention_required = attention_required OR :needsAttention
                WHERE transfer_id = :transferId AND version = :version
                """)
            .param("step", step.name())
            .param("leaseMillis", lease.toMillis())
            .param("needsAttention", step == SagaStep.MANUAL_REVIEW)
            .param("transferId", attempt.transferId())
            .param("version", attempt.version())
            .update()
        == 1;
  }
}
