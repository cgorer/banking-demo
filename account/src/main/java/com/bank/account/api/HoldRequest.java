package com.bank.account.api;

import com.bank.account.domain.Amount;
import com.bank.account.domain.Iban;

record HoldRequest(Iban iban, Amount amount) {

  HoldRequest {
    if (iban == null || amount == null) {
      throw new IllegalArgumentException("iban ve amount zorunludur");
    }
  }
}
