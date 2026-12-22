package com.bank.fastgateway.domain;

/** Ret değerlerinin adı, sözleşmedeki {@code code} ve {@code rejectionCode} değeridir. */
public enum PaymentDecision {
  ACCEPTED,
  RECEIVER_ACCOUNT_CLOSED
}
