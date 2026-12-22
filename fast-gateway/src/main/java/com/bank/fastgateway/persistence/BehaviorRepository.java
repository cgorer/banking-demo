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

  /**
   * Önceki ayarın ve sayacının yerine geçer.
   *
   * @param times davranışın uygulanacağı yeni ödeme sayısı; {@code null} ise süresiz
   */
  public void save(Iban receiverIban, BehaviorMode mode, Integer times) {
    jdbc.sql(
            """
            INSERT INTO behavior (receiver_iban, mode, remaining)
            VALUES (:receiverIban, :mode, :times)
            ON CONFLICT (receiver_iban) DO UPDATE
            SET mode = excluded.mode, remaining = excluded.remaining
            """)
        .param("receiverIban", receiverIban.value())
        .param("mode", mode.name())
        .param("times", times)
        .update();
  }

  /**
   * Geçerli davranışı verir ve sayacından bir kullanım düşer. Eş zamanlı çağrılar satır kilidinde
   * sıraya girer; sayaç dolunca {@code ACCEPT} döner.
   */
  public BehaviorMode use(Iban receiverIban) {
    return jdbc.sql(
            """
            UPDATE behavior
            SET remaining = remaining - 1
            WHERE receiver_iban = :receiverIban AND (remaining IS NULL OR remaining > 0)
            RETURNING mode
            """)
        .param("receiverIban", receiverIban.value())
        .query((row, number) -> BehaviorMode.valueOf(row.getString("mode")))
        .optional()
        .orElse(BehaviorMode.ACCEPT);
  }
}
