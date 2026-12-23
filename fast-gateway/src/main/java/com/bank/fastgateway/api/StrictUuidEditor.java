package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.StrictUuid;
import java.beans.PropertyEditorSupport;

/**
 * Yol parametrelerindeki UUID'ler için.
 *
 * <p>{@code Converter} yerine editor: Spring, hata veren bir converter'dan sonra UUID için kendi
 * gevşek editor'ını dener ve değeri yine kabul eder.
 */
class StrictUuidEditor extends PropertyEditorSupport {

  @Override
  public void setAsText(String text) {
    setValue(StrictUuid.parse(text));
  }
}
