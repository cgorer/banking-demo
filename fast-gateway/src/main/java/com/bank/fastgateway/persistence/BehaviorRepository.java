package com.bank.fastgateway.persistence;

import com.bank.fastgateway.domain.BehaviorMode;
import com.bank.fastgateway.domain.Iban;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BehaviorRepository {

  private final JdbcClient jdbc;

  BehaviorRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public void save(Iban receiverIban, BehaviorMode mode) {
    jdbc.sql(
            """
            INSERT INTO behavior (receiver_iban, mode)
            VALUES (:receiverIban, :mode)
            ON CONFLICT (receiver_iban) DO UPDATE SET mode = excluded.mode
            """)
        .param("receiverIban", receiverIban.value())
        .param("mode", mode.name())
        .update();
  }

  public BehaviorMode modeFor(Iban receiverIban) {
    return jdbc.sql("SELECT mode FROM behavior WHERE receiver_iban = :receiverIban")
        .param("receiverIban", receiverIban.value())
        .query((row, number) -> BehaviorMode.valueOf(row.getString("mode")))
        .optional()
        .orElse(BehaviorMode.ACCEPT);
  }
}
