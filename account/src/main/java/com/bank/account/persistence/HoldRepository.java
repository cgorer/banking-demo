package com.bank.account.persistence;

import com.bank.account.domain.Amount;
import com.bank.account.domain.Hold;
import com.bank.account.domain.HoldRejection;
import com.bank.account.domain.HoldState;
import com.bank.account.domain.Iban;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class HoldRepository {

  private final JdbcClient jdbc;

  HoldRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Aynı havale için eş zamanlı çağrılardan yalnızca biri {@code true} alır; diğerleri onun
   * transaction'ı bitene kadar burada bekler.
   */
  public boolean insertHeldIfAbsent(UUID transferId, Iban iban, Amount amount) {
    return jdbc.sql(
                """
                INSERT INTO hold (transfer_id, iban, amount, state)
                VALUES (:transferId, :iban, :amount, 'HELD')
                ON CONFLICT (transfer_id) DO NOTHING
                """)
            .param("transferId", transferId)
            .param("iban", iban.value())
            .param("amount", amount.value())
            .update()
        == 1;
  }

  /**
   * Bloke gelmeden ulaşan release'in kaydı (mezar taşı). Aynı havalenin commit edilmemiş blokesi
   * varsa onun transaction'ı bitene kadar burada bekler.
   */
  public boolean insertReleasedIfAbsent(UUID transferId) {
    return jdbc.sql(
                """
                INSERT INTO hold (transfer_id, state)
                VALUES (:transferId, 'RELEASED')
                ON CONFLICT (transfer_id) DO NOTHING
                """)
            .param("transferId", transferId)
            .update()
        == 1;
  }

  public void capture(UUID transferId) {
    changeState(transferId, HoldState.CAPTURED);
  }

  public void release(UUID transferId) {
    changeState(transferId, HoldState.RELEASED);
  }

  private void changeState(UUID transferId, HoldState state) {
    jdbc.sql("UPDATE hold SET state = :state WHERE transfer_id = :transferId")
        .param("transferId", transferId)
        .param("state", state.name())
        .update();
  }

  public void reject(UUID transferId, HoldRejection rejection) {
    jdbc.sql(
            """
            UPDATE hold
            SET state = 'REJECTED', rejection_code = :rejection
            WHERE transfer_id = :transferId
            """)
        .param("transferId", transferId)
        .param("rejection", rejection.name())
        .update();
  }

  public Hold get(UUID transferId) {
    return jdbc.sql(
            """
            SELECT transfer_id, iban, amount, state, rejection_code
            FROM hold
            WHERE transfer_id = :transferId
            """)
        .param("transferId", transferId)
        .query(HoldRepository::toHold)
        .single();
  }

  /** Kaydı transaction sonuna kadar kilitler; durumu değiştirecek olan önce bunu çağırır. */
  public Optional<Hold> findForUpdate(UUID transferId) {
    return jdbc.sql(
            """
            SELECT transfer_id, iban, amount, state, rejection_code
            FROM hold
            WHERE transfer_id = :transferId
            FOR UPDATE
            """)
        .param("transferId", transferId)
        .query(HoldRepository::toHold)
        .optional();
  }

  private static Hold toHold(ResultSet row, int number) throws SQLException {
    var iban = row.getString("iban");
    var amount = row.getBigDecimal("amount");
    var rejection = row.getString("rejection_code");
    return new Hold(
        row.getObject("transfer_id", UUID.class),
        iban == null ? null : new Iban(iban),
        amount == null ? null : new Amount(amount),
        HoldState.valueOf(row.getString("state")),
        rejection == null ? null : HoldRejection.valueOf(rejection));
  }
}
