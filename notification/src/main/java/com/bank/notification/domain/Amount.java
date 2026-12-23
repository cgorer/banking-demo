package com.bank.notification.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.regex.Pattern;

/** Sıfırdan büyük, tam iki ondalıklı TRY tutarı. */
public record Amount(BigDecimal value) {

  static final DecimalFormatSymbols TURKISH =
      DecimalFormatSymbols.getInstance(Locale.of("tr", "TR"));

  private static final Pattern FORMAT = Pattern.compile("(0|[1-9][0-9]{0,16})\\.[0-9]{2}");

  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public static Amount parse(String text) {
    if (text == null || !FORMAT.matcher(text).matches()) {
      throw new IllegalArgumentException("Geçersiz tutar");
    }
    var value = new BigDecimal(text);
    if (value.signum() == 0) {
      throw new IllegalArgumentException("Tutar sıfırdan büyük olmalı");
    }
    return new Amount(value);
  }

  /** Müşteri metinleri için: {@code 1.250,00}. */
  String formatted() {
    return new DecimalFormat("#,##0.00", TURKISH).format(value);
  }
}
