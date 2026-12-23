package com.bank.stock.domain;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Sıfırdan büyük, tam iki ondalıklı TRY birim fiyatı. */
public record Price(BigDecimal value) {

  private static final Pattern FORMAT = Pattern.compile("(0|[1-9][0-9]{0,16})\\.[0-9]{2}");

  public static Price parse(String text) {
    if (text == null || !FORMAT.matcher(text).matches()) {
      throw new IllegalArgumentException("Geçersiz fiyat");
    }
    var value = new BigDecimal(text);
    if (value.signum() == 0) {
      throw new IllegalArgumentException("Fiyat sıfırdan büyük olmalı");
    }
    return new Price(value);
  }
}
