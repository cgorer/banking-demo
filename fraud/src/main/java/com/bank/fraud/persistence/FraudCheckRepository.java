package com.bank.fraud.persistence;

import com.bank.fraud.domain.Amount;
import com.bank.fraud.domain.FraudCheck;
import com.bank.fraud.domain.FraudDecision;
import com.bank.fraud.domain.Iban;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FraudCheckRepository {

  private final JdbcClient jdbc;

  FraudCheckRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Eş zamanlı çağrılardan yalnızca biri {@code true} alır. */
  public boolean saveIfAbsent(FraudCheck check) {
    return jdbc.sql(
                """
                INSERT INTO fraud_check (transfer_id, receiver_iban, amount, decision)
                VALUES (:transferId, :receiverIban, :amount, :decision)
                ON CONFLICT (transfer_id) DO NOTHING
                """)
            .param("transferId", check.transferId())
            .param("receiverIban", check.receiverIban().value())
            .param("amount", check.amount().value())
            .param("decision", check.decision().name())
            .update()
        == 1;
  }

  public FraudCheck get(UUID transferId) {
    return jdbc.sql(
            """
            SELECT transfer_id, receiver_iban, amount, decision
            FROM fraud_check
            WHERE transfer_id = :transferId
            """)
        .param("transferId", transferId)
        .query((row, number) ->
            new FraudCheck(
                row.getObject("transfer_id", UUID.class),
                new Iban(row.getString("receiver_iban")),
                new Amount(row.getBigDecimal("amount")),
                FraudDecision.valueOf(row.getString("decision"))))
        .single();
  }

  public boolean isBlacklisted(Iban iban) {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM blacklist WHERE iban = :iban)")
        .param("iban", iban.value())
        .query(Boolean.class)
        .single();
  }
}
