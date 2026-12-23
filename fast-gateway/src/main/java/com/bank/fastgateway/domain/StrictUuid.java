package com.bank.fastgateway.domain;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * {@link UUID#fromString} "1-1-1-1-1" gibi kısa parçaları sıfırla tamamlayıp başka bir kimliğe
 * çevirir; burada tam biçim zorunludur.
 */
public final class StrictUuid {

  private static final Pattern FORMAT =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

  private StrictUuid() {}

  public static UUID parse(String text) {
    if (!FORMAT.matcher(text).matches()) {
      throw new IllegalArgumentException("Geçersiz UUID");
    }
    return UUID.fromString(text);
  }
}
