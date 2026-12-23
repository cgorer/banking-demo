package com.bank.stock.domain;

/** Simülatörün bir emre vereceği tepki. */
public enum BehaviorMode {
  ACCEPT,
  REJECT,
  UNAVAILABLE,
  /** Emri gerçekleştirir, kaydeder, cevap vermez. */
  ACCEPT_NO_RESPONSE,
  /** Kaydetmez, cevap vermez. */
  DROP_NO_RESPONSE
}
