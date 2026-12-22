package com.bank.notification.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.math.BigInteger;
import java.util.regex.Pattern;

/** Biçimi ve mod-97 kontrol basamağı doğrulanmış Türkiye IBAN'ı. */
public record Iban(String value) {

  private static final Pattern FORMAT = Pattern.compile("TR[0-9]{8}[0-9A-Z]{16}");
  private static final BigInteger MODULUS = BigInteger.valueOf(97);

  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public Iban {
    if (value == null || !FORMAT.matcher(value).matches() || !hasValidChecksum(value)) {
      throw new IllegalArgumentException("Geçersiz IBAN");
    }
  }

  /** Log ve müşteri metinleri için; tam IBAN buralara yazılmaz. */
  public String masked() {
    return value.substring(0, 4) + " **** " + value.substring(value.length() - 4);
  }

  @Override
  public String toString() {
    return masked();
  }

  private static boolean hasValidChecksum(String iban) {
    var digits = new StringBuilder();
    (iban.substring(4) + iban.substring(0, 4))
        .chars()
        .forEach(c -> digits.append(Character.digit(c, 36)));
    return new BigInteger(digits.toString()).mod(MODULUS).equals(BigInteger.ONE);
  }
}
