package com.bank.notification.persistence;

import com.bank.notification.domain.Amount;
import com.bank.notification.domain.Iban;
import com.bank.notification.domain.Outcome;
import com.bank.notification.domain.StockOrderFailureCode;
import com.bank.notification.domain.StockOrderNotification;
import com.bank.notification.domain.Symbol;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class StockOrderNotificationRepository {

  private final JdbcClient jdbc;

  StockOrderNotificationRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Eş zamanlı çağrılardan yalnızca biri {@code true} alır. */
  public boolean saveIfAbsent(StockOrderNotification notification) {
    var failureCode = notification.failureCode();
    return jdbc.sql(
                """
                INSERT INTO stock_order_notification
                    (order_id, sender_iban, symbol, quantity, price, amount, outcome, failure_code,
                     message)
                VALUES
                    (:orderId, :senderIban, :symbol, :quantity, :price, :amount, :outcome,
                     :failureCode, :message)
                ON CONFLICT (order_id) DO NOTHING
                """)
            .param("orderId", notification.orderId())
            .param("senderIban", notification.senderIban().value())
            .param("symbol", notification.symbol().value())
            .param("quantity", notification.quantity())
            .param("price", notification.price().value())
            .param("amount", notification.amount().value())
            .param("outcome", notification.outcome().name())
            .param("failureCode", failureCode == null ? null : failureCode.name())
            .param("message", notification.message())
            .update()
        == 1;
  }

  public StockOrderNotification get(UUID orderId) {
    return jdbc.sql(
            """
            SELECT order_id, sender_iban, symbol, quantity, price, amount, outcome, failure_code
            FROM stock_order_notification
            WHERE order_id = :orderId
            """)
        .param("orderId", orderId)
        .query((row, number) -> read(row))
        .single();
  }

  private static StockOrderNotification read(ResultSet row) throws SQLException {
    var failureCode = row.getString("failure_code");
    return new StockOrderNotification(
        row.getObject("order_id", UUID.class),
        new Iban(row.getString("sender_iban")),
        new Symbol(row.getString("symbol")),
        row.getLong("quantity"),
        new Amount(row.getBigDecimal("price")),
        new Amount(row.getBigDecimal("amount")),
        Outcome.valueOf(row.getString("outcome")),
        failureCode == null ? null : StockOrderFailureCode.valueOf(failureCode));
  }
}
