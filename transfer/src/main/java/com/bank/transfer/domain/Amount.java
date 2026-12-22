package com.bank.transfer.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Sıfırdan büyük TRY tutarı. Girişte en fazla iki ondalık kabul edilir, değer hep iki ondalıkla
 * tutulur; böylece "100" ile "100.00" eşittir.
 */
public record Amount(BigDecimal value) {

  private static final Pattern FORMAT = Pattern.compile("(0|[1-9][0-9]{0,16})(\\.[0-9]{1,2})?");

  public Amount {
    value = value.setScale(2);
    if (value.signum() <= 0) {
      throw new IllegalArgumentException("Tutar sıfırdan büyük olmalı");
    }
  }

  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public static Amount parse(String text) {
    if (text == null || !FORMAT.matcher(text).matches()) {
      throw new IllegalArgumentException("Geçersiz tutar");
    }
    return new Amount(new BigDecimal(text));
  }

  @Override
  public String toString() {
    return value.toPlainString();
  }
}
