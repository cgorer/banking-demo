package com.bank.account.domain;

import java.util.UUID;

public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(UUID transferId) {
    super("Havale için farklı içerikli bloke kaydı var: " + transferId);
  }
}
