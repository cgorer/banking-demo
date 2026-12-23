package com.bank.stock.domain;

import java.util.UUID;

public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(UUID orderId) {
    super("Emir farklı içerikle gönderilmiş: " + orderId);
  }
}
