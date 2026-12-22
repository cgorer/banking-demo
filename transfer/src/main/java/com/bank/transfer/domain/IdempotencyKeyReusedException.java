package com.bank.transfer.domain;

public class IdempotencyKeyReusedException extends RuntimeException {

  public IdempotencyKeyReusedException() {
    super("Idempotency-Key farklı içerikli bir havale için kullanılmış");
  }
}
