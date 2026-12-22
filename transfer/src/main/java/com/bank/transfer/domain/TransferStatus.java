package com.bank.transfer.domain;

/** Müşterinin gördüğü durum; saga'nın iç adımından ayrıdır (SPEC 3.3). */
public enum TransferStatus {
  PENDING,
  COMPLETED,
  REJECTED,
  FAILED
}
