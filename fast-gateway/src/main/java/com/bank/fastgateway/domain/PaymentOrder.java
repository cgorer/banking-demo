package com.bank.fastgateway.domain;

import java.util.UUID;

/** Karşı bankaya gelen ödeme isteği. */
public record PaymentOrder(UUID transferId, Iban senderIban, Iban receiverIban, Amount amount) {

  public boolean hasSameContentAs(PaymentOrder other) {
    return transferId.equals(other.transferId)
        && senderIban.equals(other.senderIban)
        && receiverIban.equals(other.receiverIban)
        && amount.value().compareTo(other.amount.value()) == 0;
  }
}
