package com.bank.transfer.domain;

/**
 * Havalenin ve hisse emrinin hata kodları; hangisinin hangi uçta görülebileceği {@code
 * contracts/transfer.yaml} içindedir.
 */
public enum FailureCode {
  FRAUD_LIMIT_EXCEEDED,
  FRAUD_BLACKLISTED,
  FRAUD_UNAVAILABLE,
  INSUFFICIENT_FUNDS,
  ACCOUNT_NOT_FOUND,
  ACCOUNT_UNAVAILABLE,
  RECEIVER_ACCOUNT_CLOSED,
  FAST_REJECTED,
  FAST_UNAVAILABLE,
  STOCK_REJECTED,
  STOCK_UNAVAILABLE,
  INTERNAL_ERROR
}
