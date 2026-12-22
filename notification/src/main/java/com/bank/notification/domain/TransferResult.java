package com.bank.notification.domain;

/** Sonuç ile hata kodu birlikte tutarlıdır: kod yalnızca başarısız sonuçta bulunur. */
public record TransferResult(Outcome outcome, FailureCode failureCode) {

  public TransferResult {
    if (outcome == null) {
      throw new IllegalArgumentException("outcome zorunludur");
    }
    if ((outcome == Outcome.COMPLETED) != (failureCode == null)) {
      throw new IllegalArgumentException("failureCode sonuçla uyuşmuyor");
    }
  }
}
