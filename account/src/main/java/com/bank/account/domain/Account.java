package com.bank.account.domain;

import java.math.BigDecimal;

public record Account(Iban iban, BigDecimal balance, BigDecimal held) {

  public BigDecimal available() {
    return balance.subtract(held);
  }
}
