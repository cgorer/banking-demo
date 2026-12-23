package com.bank.notification.messaging;

import com.bank.notification.domain.Amount;
import com.bank.notification.domain.Iban;
import com.bank.notification.domain.Outcome;
import com.bank.notification.domain.StockOrderFailureCode;
import com.bank.notification.domain.StockOrderNotification;
import com.bank.notification.domain.Symbol;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

/** Sözleşmesi {@code contracts/stock-order-events.schema.json}; tanınmayan alanlar yok sayılır. */
record StockOrderFinished(
    UUID orderId,
    Iban senderIban,
    Symbol symbol,
    Long quantity,
    Amount price,
    Amount amount,
    Outcome outcome,
    @JsonProperty(required = true) StockOrderFailureCode failureCode,
    Instant occurredAt) {

  StockOrderFinished {
    if (orderId == null
        || senderIban == null
        || symbol == null
        || quantity == null
        || price == null
        || amount == null
        || occurredAt == null) {
      throw new IllegalArgumentException(
          "orderId, senderIban, symbol, quantity, price, amount ve occurredAt zorunludur");
    }
  }

  StockOrderNotification toNotification() {
    return new StockOrderNotification(
        orderId, senderIban, symbol, quantity, price, amount, outcome, failureCode);
  }
}
