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
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class StockOrderRepository {

  private static final String SELECT =
      """
      SELECT id, sender_iban, symbol, quantity, price, status, failure_code, attention_required
      FROM stock_order
      """;

  private final JdbcClient jdbc;

  StockOrderRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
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
