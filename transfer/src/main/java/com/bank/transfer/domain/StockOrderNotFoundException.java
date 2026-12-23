package com.bank.transfer.domain;

import java.util.UUID;

public class StockOrderNotFoundException extends RuntimeException {

  public StockOrderNotFoundException(UUID orderId) {
    super("Hisse emri yok: " + orderId);
  }
}
