package com.bank.notification.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.regex.Pattern;

/** Hisse kodu. */
public record Symbol(String value) {

  private static final Pattern FORMAT = Pattern.compile("[A-Z0-9]{3,6}");

  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public Symbol {
    if (value == null || !FORMAT.matcher(value).matches()) {
      throw new IllegalArgumentException("Geçersiz hisse kodu");
    }
  }
}
