package com.bank.fastgateway.domain;

import java.util.UUID;

public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(UUID transferId) {
    super("Ödeme farklı içerikle gönderilmiş: " + transferId);
  }
}
