package com.bank.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class IbanTest {

  @ParameterizedTest
  @ValueSource(strings = {"TR330006100519786457841326", "TR540006400000000000002001"})
  void acceptsValidIban(String text) {
    assertThat(new Iban(text).value()).isEqualTo(text);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "TR340006100519786457841326", // kontrol basamağı yanlış
        "TR33000610051978645784132", // 25 karakter
        "TR3300061005197864578413260", // 27 karakter
        "DE89370400440532013000",
        "tr330006100519786457841326",
        "TR33 0006 1005 1978 6457 8413 26"
      })
  void rejectsInvalidIban(String text) {
    assertThatIllegalArgumentException().isThrownBy(() -> new Iban(text));
  }

  @Test
  void textFormNeverContainsTheFullIban() {
    var iban = new Iban("TR540006400000000000002001");

    assertThat(iban.masked()).isEqualTo("TR54 **** 2001");
    assertThat(iban).hasToString("TR54 **** 2001");
  }
}
