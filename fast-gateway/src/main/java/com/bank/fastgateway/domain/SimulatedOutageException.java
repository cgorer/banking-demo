package com.bank.fastgateway.domain;

/** Simülatör kapalıymış gibi davranır; ödeme işlenmez ve kaydedilmez. */
public class SimulatedOutageException extends RuntimeException {

  public SimulatedOutageException() {
    super("Simülatör UNAVAILABLE modunda");
  }
}
