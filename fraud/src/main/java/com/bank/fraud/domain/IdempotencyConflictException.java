package com.bank.fraud.domain;

import java.util.UUID;

public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(UUID transferId) {
    super("Havale farklı içerikle değerlendirilmiş: " + transferId);
  }
}
