package com.bank.fraud.domain;

import java.util.UUID;

/** Bir havale için verilmiş, değişmeyen karar. */
public record FraudCheck(
    UUID transferId, Iban receiverIban, Amount amount, FraudDecision decision) {

  public boolean isFor(Iban receiverIban, Amount amount) {
    return this.receiverIban.equals(receiverIban)
        && this.amount.value().compareTo(amount.value()) == 0;
  }
}
