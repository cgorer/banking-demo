package com.bank.transfer.domain;

/** Saga'nın sıradaki işi (SPEC 3.3). */
public enum SagaStep {
  FRAUD_CHECK,
  HOLD,
  FAST_SEND,
  CAPTURE,
  NOTIFY,
  DONE,
  /** Otomatik ilerlemez; bir insan inceler. */
  MANUAL_REVIEW;

  /** Bu adımda yapılacak bir uzak çağrı var mı? */
  public boolean isActive() {
    return switch (this) {
      case FRAUD_CHECK, HOLD, FAST_SEND, CAPTURE, NOTIFY -> true;
      case DONE, MANUAL_REVIEW -> false;
    };
  }
}
