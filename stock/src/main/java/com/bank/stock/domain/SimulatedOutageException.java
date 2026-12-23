package com.bank.stock.domain;

/** Simülatör kapalıymış gibi davranır; emir işlenmez ve kaydedilmez. */
public class SimulatedOutageException extends RuntimeException {

  public SimulatedOutageException() {
    super("Simülatör UNAVAILABLE modunda");
  }
}
