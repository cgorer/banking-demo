package com.bank.fraud.domain;

/** Ret değerlerinin adı, sözleşmedeki {@code code} değeridir. */
public enum FraudDecision {
  APPROVED,
  FRAUD_LIMIT_EXCEEDED,
  FRAUD_BLACKLISTED
}
