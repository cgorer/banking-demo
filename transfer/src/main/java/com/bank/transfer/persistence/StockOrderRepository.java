package com.bank.transfer.persistence;

import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.StockOrder;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.domain.Symbol;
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
public class StockOrderRepository {

  private static final String SELECT =
      """
      SELECT id, sender_iban, symbol, quantity, price, status, failure_code, attention_required
      FROM stock_order
      """;

  private final JdbcClient jdbc;
  private final OutboxRepository outbox;

  StockOrderRepository(JdbcClient jdbc, OutboxRepository outbox) {
    this.jdbc = jdbc;
    this.outbox = outbox;
  }

  /**
   * Aynı anahtarla eş zamanlı çağrılardan yalnızca biri {@code true} alır; diğerleri onun
   * transaction'ı bitene kadar bekler.
   */
  public boolean saveIfKeyIsNew(IdempotencyKey key, UUID id, StockPurchase purchase) {
    return jdbc.sql(
                """
                INSERT INTO stock_order (id, idempotency_key, sender_iban, symbol, quantity, price,
                                         amount, status)
                VALUES (:id, :key, :senderIban, :symbol, :quantity, :price, :amount, 'PENDING')
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
            .param("id", id)
            .param("key", key.value())
            .param("senderIban", purchase.senderIban().value())
            .param("symbol", purchase.symbol().value())
            .param("quantity", purchase.quantity())
            .param("price", purchase.price().value())
            .param("amount", purchase.amount().value())
            .update()
        == 1;
  }

  public StockOrder getByKey(IdempotencyKey key) {
    return jdbc.sql(SELECT + "WHERE idempotency_key = :key")
        .param("key", key.value())
        .query(StockOrderRepository::toOrder)
        .single();
  }

  public Optional<StockOrder> find(UUID id) {
    return jdbc.sql(SELECT + "WHERE id = :id")
        .param("id", id)
        .query(StockOrderRepository::toOrder)
        .optional();
  }

  /** En eski önce; kalanlar sonraki aramada gelir. */
  public List<UUID> findUnstarted() {
    return jdbc.sql(
            "SELECT id FROM stock_order WHERE NOT workflow_started ORDER BY created_at LIMIT 100")
        .query(UUID.class)
        .list();
  }

  public void markWorkflowStarted(UUID id) {
    update("workflow_started = true", id);
  }

  /** Sonuç ve olayı ya birlikte yazılır ya da hiç yazılmaz. */
  @Transactional
  public void complete(UUID id) {
    finish(id, TransferStatus.COMPLETED, null);
  }

  @Transactional
  public void reject(UUID id, FailureCode failureCode) {
    finish(id, TransferStatus.REJECTED, failureCode);
  }

  @Transactional
  public void fail(UUID id, FailureCode failureCode) {
    finish(id, TransferStatus.FAILED, failureCode);
  }

  private void finish(UUID id, TransferStatus status, FailureCode failureCode) {
    jdbc.sql(
            """
            UPDATE stock_order
            SET status = :status, failure_code = :failureCode, attention_required = false
            WHERE id = :id
            """)
        .param("id", id)
        .param("status", status.name())
        .param("failureCode", failureCode == null ? null : failureCode.name())
        .update();
    outbox.addFinished(find(id).orElseThrow());
  }

  /** İşaret, emir sonuçlanınca kalkar. */
  public void requireAttention(UUID id) {
    update("attention_required = true", id);
  }

  private void update(String change, UUID id) {
    jdbc.sql("UPDATE stock_order SET " + change + " WHERE id = :id").param("id", id).update();
  }

  private static StockOrder toOrder(ResultSet row, int number) throws SQLException {
    var failureCode = row.getString("failure_code");
    return new StockOrder(
        row.getObject("id", UUID.class),
        new StockPurchase(
            new Iban(row.getString("sender_iban")),
            new Symbol(row.getString("symbol")),
            row.getLong("quantity"),
            new Amount(row.getBigDecimal("price"))),
        TransferStatus.valueOf(row.getString("status")),
        failureCode == null ? null : FailureCode.valueOf(failureCode),
        row.getBoolean("attention_required"));
  }
}
