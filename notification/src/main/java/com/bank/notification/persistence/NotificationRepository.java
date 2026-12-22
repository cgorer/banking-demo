package com.bank.notification.persistence;

import com.bank.notification.domain.Amount;
import com.bank.notification.domain.FailureCode;
import com.bank.notification.domain.Iban;
import com.bank.notification.domain.Notification;
import com.bank.notification.domain.Outcome;
import com.bank.notification.domain.TransferResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationRepository {

  private final JdbcClient jdbc;

  NotificationRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Eş zamanlı çağrılardan yalnızca biri {@code true} alır. */
  public boolean saveIfAbsent(Notification notification) {
    var failureCode = notification.result().failureCode();
    return jdbc.sql(
                """
                INSERT INTO notification
                    (transfer_id, sender_iban, receiver_iban, amount, outcome, failure_code, message)
                VALUES
                    (:transferId, :senderIban, :receiverIban, :amount, :outcome, :failureCode, :message)
                ON CONFLICT (transfer_id) DO NOTHING
                """)
            .param("transferId", notification.transferId())
            .param("senderIban", notification.senderIban().value())
            .param("receiverIban", notification.receiverIban().value())
            .param("amount", notification.amount().value())
            .param("outcome", notification.result().outcome().name())
            .param("failureCode", failureCode == null ? null : failureCode.name())
            .param("message", notification.message())
            .update()
        == 1;
  }

  public Notification get(UUID transferId) {
    return jdbc.sql(
            """
            SELECT transfer_id, sender_iban, receiver_iban, amount, outcome, failure_code
            FROM notification
            WHERE transfer_id = :transferId
            """)
        .param("transferId", transferId)
        .query((row, number) -> read(row))
        .single();
  }

  private static Notification read(ResultSet row) throws SQLException {
    var failureCode = row.getString("failure_code");
    return new Notification(
        row.getObject("transfer_id", UUID.class),
        new Iban(row.getString("sender_iban")),
        new Iban(row.getString("receiver_iban")),
        new Amount(row.getBigDecimal("amount")),
        new TransferResult(
            Outcome.valueOf(row.getString("outcome")),
            failureCode == null ? null : FailureCode.valueOf(failureCode)));
  }
}
