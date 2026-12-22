package com.bank.fastgateway.persistence;

import com.bank.fastgateway.domain.Amount;
import com.bank.fastgateway.domain.Iban;
import com.bank.fastgateway.domain.Payment;
import com.bank.fastgateway.domain.PaymentDecision;
import com.bank.fastgateway.domain.PaymentOrder;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {

  private final JdbcClient jdbc;

  PaymentRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Eş zamanlı çağrılardan yalnızca biri {@code true} alır. */
  public boolean saveIfAbsent(Payment payment) {
    var order = payment.order();
    return jdbc.sql(
                """
                INSERT INTO payment (transfer_id, sender_iban, receiver_iban, amount, decision)
                VALUES (:transferId, :senderIban, :receiverIban, :amount, :decision)
                ON CONFLICT (transfer_id) DO NOTHING
                """)
            .param("transferId", order.transferId())
            .param("senderIban", order.senderIban().value())
            .param("receiverIban", order.receiverIban().value())
            .param("amount", order.amount().value())
            .param("decision", payment.decision().name())
            .update()
        == 1;
  }

  public Optional<Payment> find(UUID transferId) {
    return jdbc.sql(
            """
            SELECT transfer_id, sender_iban, receiver_iban, amount, decision
            FROM payment
            WHERE transfer_id = :transferId
            """)
        .param("transferId", transferId)
        .query((row, number) ->
            new Payment(
                new PaymentOrder(
                    row.getObject("transfer_id", UUID.class),
                    new Iban(row.getString("sender_iban")),
                    new Iban(row.getString("receiver_iban")),
                    new Amount(row.getBigDecimal("amount"))),
                PaymentDecision.valueOf(row.getString("decision"))))
        .optional();
  }
}
