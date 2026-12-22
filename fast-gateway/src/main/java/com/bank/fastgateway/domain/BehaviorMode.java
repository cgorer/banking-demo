package com.bank.fastgateway.domain;

/** Simülatörün bir ödemeye vereceği tepki. */
public enum BehaviorMode {
  ACCEPT,
  REJECT,
  UNAVAILABLE,
  /** Kabul eder, kaydeder, cevap vermez. */
  ACCEPT_NO_RESPONSE,
  /** Kaydetmez, cevap vermez. */
  DROP_NO_RESPONSE
}
