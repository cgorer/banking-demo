package com.bank.account.persistence;

import com.bank.account.domain.Account;
import com.bank.account.domain.Amount;
import com.bank.account.domain.Iban;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

  private final JdbcClient jdbc;

  AccountRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<Account> find(Iban iban) {
    return jdbc.sql("SELECT iban, balance, held FROM account WHERE iban = :iban")
        .param("iban", iban.value())
        .query((row, number) ->
            new Account(
                new Iban(row.getString("iban")),
                row.getBigDecimal("balance"),
                row.getBigDecimal("held")))
        .optional();
  }

  /**
   * Bakiye kontrolü ile bloke tek {@code UPDATE}'tedir; eş zamanlı istekler satır kilidinde sıraya
   * girer ve koşul güncel bakiyeyle yeniden değerlendirilir.
   *
   * @return hesap yoksa ya da kullanılabilir bakiye yetmiyorsa {@code false}
   */
  public boolean hold(Iban iban, Amount amount) {
    return jdbc.sql(
                """
                UPDATE account
                SET held = held + :amount
                WHERE iban = :iban AND balance - held >= :amount
                """)
            .param("iban", iban.value())
            .param("amount", amount.value())
            .update()
        == 1;
  }
}
