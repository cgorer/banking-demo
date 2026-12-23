package com.bank.stock.domain;

import java.util.UUID;

/** Hisse alım emri: tam {@code price}'tan {@code quantity} adet. */
public record Order(UUID orderId, Iban senderIban, Symbol symbol, long quantity, Price price) {

  public Order {
    if (quantity < 1) {
      throw new IllegalArgumentException("Adet en az 1 olmalı");
    }
  }

  public boolean hasSameContentAs(Order other) {
    return orderId.equals(other.orderId)
        && senderIban.equals(other.senderIban)
        && symbol.equals(other.symbol)
        && quantity == other.quantity
        && price.value().compareTo(other.price.value()) == 0;
  }
}
