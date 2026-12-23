package com.bank.transfer.persistence;

import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.NotificationStatus;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.domain.TransferStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TransferRepository {

  private static final String SELECT =
      """
      SELECT id, sender_iban, receiver_iban, amount, status, failure_code, notification_status,
             attention_required
      FROM transfer
      """;

  private final JdbcClient jdbc;
  private final OutboxRepository outbox;

  TransferRepository(JdbcClient jdbc, OutboxRepository outbox) {
    this.jdbc = jdbc;
    this.outbox = outbox;
  }

  /**
   * Aynı anahtarla eş zamanlı çağrılardan yalnızca biri {@code true} alır; diğerleri onun
   * transaction'ı bitene kadar bekler.
   */
  public boolean saveIfKeyIsNew(IdempotencyKey key, UUID id, TransferOrder order) {
    return jdbc.sql(
                """
                INSERT INTO transfer (id, idempotency_key, sender_iban, receiver_iban, amount,
                                      status, notification_status)
                VALUES (:id, :key, :senderIban, :receiverIban, :amount, 'PENDING', 'PENDING')
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
            .param("id", id)
            .param("key", key.value())
            .param("senderIban", order.senderIban().value())
            .param("receiverIban", order.receiverIban().value())
            .param("amount", order.amount().value())
            .update()
        == 1;
  }

  public Transfer getByKey(IdempotencyKey key) {
    return jdbc.sql(SELECT + "WHERE idempotency_key = :key")
        .param("key", key.value())
        .query(TransferRepository::toTransfer)
        .single();
  }

  public Optional<Transfer> find(UUID id) {
    return jdbc.sql(SELECT + "WHERE id = :id")
        .param("id", id)
        .query(TransferRepository::toTransfer)
        .optional();
  }

  /** En eski önce; kalanlar sonraki aramada gelir. */
  public List<UUID> findUnstarted() {
    return jdbc.sql(
            "SELECT id FROM transfer WHERE NOT workflow_started ORDER BY created_at LIMIT 100")
        .query(UUID.class)
        .list();
  }

  public void markWorkflowStarted(UUID id) {
    update("workflow_started = true", id);
  }

  /** Sonuç ve olayı ya birlikte yazılır ya da hiç yazılmaz; {@code reject} ve {@code fail} de. */
  @Transactional
  public void complete(UUID id) {
    update("status = 'COMPLETED', attention_required = false", id);
    outbox.addFinished(get(id));
  }

  @Transactional
  public void reject(UUID id, FailureCode failureCode) {
    finishUnsuccessfully(id, TransferStatus.REJECTED, failureCode);
  }

  @Transactional
  public void fail(UUID id, FailureCode failureCode) {
    finishUnsuccessfully(id, TransferStatus.FAILED, failureCode);
  }

  private void finishUnsuccessfully(UUID id, TransferStatus status, FailureCode failureCode) {
    jdbc.sql(
            """
            UPDATE transfer
            SET status = :status, failure_code = :failureCode, attention_required = false
            WHERE id = :id
            """)
        .param("id", id)
        .param("status", status.name())
        .param("failureCode", failureCode.name())
        .update();
    outbox.addFinished(get(id));
  }

  /** Sonuçlanmış havalenin olayı yoksa yazar. */
  public void addMissingEvent(UUID id) {
    outbox.addFinished(get(id));
  }

  private Transfer get(UUID id) {
    return find(id).orElseThrow();
  }

  public void markNotified(UUID id) {
    update("notification_status = 'SENT'", id);
  }

  public void markNotificationFailed(UUID id) {
    update("notification_status = 'FAILED'", id);
  }

  /** İşaret, havale sonuçlanınca kalkar. */
  public void requireAttention(UUID id) {
    update("attention_required = true", id);
  }

  private void update(String change, UUID id) {
    jdbc.sql("UPDATE transfer SET " + change + " WHERE id = :id").param("id", id).update();
  }

  private static Transfer toTransfer(ResultSet row, int number) throws SQLException {
    var failureCode = row.getString("failure_code");
    return new Transfer(
        row.getObject("id", UUID.class),
        new TransferOrder(
            new Iban(row.getString("sender_iban")),
            new Iban(row.getString("receiver_iban")),
            new Amount(row.getBigDecimal("amount"))),
        TransferStatus.valueOf(row.getString("status")),
        failureCode == null ? null : FailureCode.valueOf(failureCode),
        NotificationStatus.valueOf(row.getString("notification_status")),
        row.getBoolean("attention_required"));
  }
}
