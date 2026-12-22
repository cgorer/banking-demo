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
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TransferRepository {

  private static final String SELECT =
      """
      SELECT t.id, t.sender_iban, t.receiver_iban, t.amount, t.status, t.failure_code,
             t.notification_status, s.attention_required
      FROM transfer t JOIN saga s ON s.transfer_id = t.id
      """;

  private final JdbcClient jdbc;

  TransferRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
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
    return jdbc.sql(SELECT + "WHERE t.idempotency_key = :key")
        .param("key", key.value())
        .query(TransferRepository::toTransfer)
        .single();
  }

  public Optional<Transfer> find(UUID id) {
    return jdbc.sql(SELECT + "WHERE t.id = :id")
        .param("id", id)
        .query(TransferRepository::toTransfer)
        .optional();
  }

  public void complete(UUID id) {
    jdbc.sql("UPDATE transfer SET status = 'COMPLETED' WHERE id = :id").param("id", id).update();
  }

  public void markNotified(UUID id) {
    jdbc.sql("UPDATE transfer SET notification_status = 'SENT' WHERE id = :id")
        .param("id", id)
        .update();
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
