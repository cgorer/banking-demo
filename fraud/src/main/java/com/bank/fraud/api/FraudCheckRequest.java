package com.bank.fraud.api;

import com.bank.fraud.domain.Amount;
import com.bank.fraud.domain.Iban;

record FraudCheckRequest(Iban receiverIban, Amount amount) {

  FraudCheckRequest {
    if (receiverIban == null || amount == null) {
      throw new IllegalArgumentException("receiverIban ve amount zorunludur");
    }
  }
}
