package com.bank.notification.domain;

import java.util.UUID;

public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(UUID transferId) {
    super("Bildirim farklı içerikle gönderilmiş: " + transferId);
  }
}
