package com.bank.stock.persistence;

import com.bank.stock.domain.BehaviorMode;
import com.bank.stock.domain.Symbol;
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
   * @param times davranışın uygulanacağı yeni emir sayısı; {@code null} ise süresiz
   */
  public void save(Symbol symbol, BehaviorMode mode, Integer times) {
    jdbc.sql(
            """
            INSERT INTO behavior (symbol, mode, remaining)
            VALUES (:symbol, :mode, :times)
            ON CONFLICT (symbol) DO UPDATE
            SET mode = excluded.mode, remaining = excluded.remaining
            """)
        .param("symbol", symbol.value())
        .param("mode", mode.name())
        .param("times", times)
        .update();
  }

  /**
   * Geçerli davranışı verir ve sayacından bir kullanım düşer. Eş zamanlı çağrılar satır kilidinde
   * sıraya girer; sayaç dolunca {@code ACCEPT} döner.
   */
  public BehaviorMode use(Symbol symbol) {
    return jdbc.sql(
            """
            UPDATE behavior
            SET remaining = remaining - 1
            WHERE symbol = :symbol AND (remaining IS NULL OR remaining > 0)
            RETURNING mode
            """)
        .param("symbol", symbol.value())
        .query((row, number) -> BehaviorMode.valueOf(row.getString("mode")))
        .optional()
        .orElse(BehaviorMode.ACCEPT);
  }
}
