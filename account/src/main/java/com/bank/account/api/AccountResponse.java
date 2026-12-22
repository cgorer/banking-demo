package com.bank.account.api;

import com.bank.account.domain.Account;

record AccountResponse(String iban, String balance, String held, String available) {

  static AccountResponse of(Account account) {
    return new AccountResponse(
        account.iban().value(),
        account.balance().toPlainString(),
        account.held().toPlainString(),
        account.available().toPlainString());
  }
}
