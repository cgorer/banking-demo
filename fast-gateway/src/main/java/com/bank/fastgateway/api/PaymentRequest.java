package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.Amount;
import com.bank.fastgateway.domain.Iban;

record PaymentRequest(Iban senderIban, Iban receiverIban, Amount amount) {

  PaymentRequest {
    if (senderIban == null || receiverIban == null || amount == null) {
      throw new IllegalArgumentException("senderIban, receiverIban ve amount zorunludur");
    }
  }
}
