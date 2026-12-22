package com.bank.transfer.domain;

/** İstemcinin her yeni havale için ürettiği anahtar. */
public record IdempotencyKey(String value) {

  private static final int MAX_LENGTH = 100;

  public IdempotencyKey {
    if (value == null || value.isEmpty() || value.length() > MAX_LENGTH) {
      throw new IllegalArgumentException("Idempotency-Key 1-100 karakter olmalı");
    }
  }
}
