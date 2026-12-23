package com.bank.stock.persistence;

import com.bank.stock.domain.DecidedOrder;
import com.bank.stock.domain.Iban;
import com.bank.stock.domain.Order;
import com.bank.stock.domain.OrderDecision;
import com.bank.stock.domain.Price;
import com.bank.stock.domain.Symbol;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

  private final JdbcClient jdbc;

  OrderRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Eş zamanlı çağrılardan yalnızca biri {@code true} alır. */
  public boolean saveIfAbsent(DecidedOrder decided) {
    var order = decided.order();
    return jdbc.sql(
                """
                INSERT INTO stock_order (order_id, sender_iban, symbol, quantity, price, decision)
                VALUES (:orderId, :senderIban, :symbol, :quantity, :price, :decision)
                ON CONFLICT (order_id) DO NOTHING
                """)
            .param("orderId", order.orderId())
            .param("senderIban", order.senderIban().value())
            .param("symbol", order.symbol().value())
            .param("quantity", order.quantity())
            .param("price", order.price().value())
            .param("decision", decided.decision().name())
            .update()
        == 1;
  }

  public Optional<DecidedOrder> find(UUID orderId) {
    return jdbc.sql(
            """
            SELECT order_id, sender_iban, symbol, quantity, price, decision
            FROM stock_order
            WHERE order_id = :orderId
            """)
        .param("orderId", orderId)
        .query((row, number) ->
            new DecidedOrder(
                new Order(
                    row.getObject("order_id", UUID.class),
                    new Iban(row.getString("sender_iban")),
                    new Symbol(row.getString("symbol")),
                    row.getLong("quantity"),
                    new Price(row.getBigDecimal("price"))),
                OrderDecision.valueOf(row.getString("decision"))))
        .optional();
  }
}
