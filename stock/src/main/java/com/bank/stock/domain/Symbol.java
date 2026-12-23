package com.bank.stock.domain;

import java.util.regex.Pattern;

/** Hisse kodu. */
public record Symbol(String value) {

  private static final Pattern FORMAT = Pattern.compile("[A-Z0-9]{3,6}");

  public Symbol {
    if (value == null || !FORMAT.matcher(value).matches()) {
      throw new IllegalArgumentException("Geçersiz hisse kodu");
    }
  }
}
