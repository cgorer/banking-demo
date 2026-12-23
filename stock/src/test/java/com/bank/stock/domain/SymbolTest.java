package com.bank.stock.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SymbolTest {

  @ParameterizedTest
  @ValueSource(strings = {"THYAO", "SAS", "A1CAP", "QNBTR1"})
  void acceptsValidSymbol(String text) {
    assertThat(new Symbol(text).value()).isEqualTo(text);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "TH", "THYAO12", "thyao", "THY AO", "THYAO\n", "ŞİŞE"})
  void rejectsInvalidSymbol(String text) {
    assertThatIllegalArgumentException().isThrownBy(() -> new Symbol(text));
  }
}
