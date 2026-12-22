package com.bank.notification.api;

import java.beans.PropertyEditorSupport;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Yol parametrelerindeki UUID'ler için. {@link UUID#fromString} "1-1-1-1-1" gibi kısa parçaları
 * sıfırla tamamlayıp başka bir kimliğe çevirir; burada tam biçim zorunludur.
 *
 * <p>{@code Converter} yerine editor: Spring, hata veren bir converter'dan sonra UUID için kendi
 * gevşek editor'ını dener ve değeri yine kabul eder.
 */
class StrictUuidEditor extends PropertyEditorSupport {

  private static final Pattern FORMAT =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

  @Override
  public void setAsText(String text) {
    if (!FORMAT.matcher(text).matches()) {
      throw new IllegalArgumentException("Geçersiz UUID");
    }
    setValue(UUID.fromString(text));
  }
}
