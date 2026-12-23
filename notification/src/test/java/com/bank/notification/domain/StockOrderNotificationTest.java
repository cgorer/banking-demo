package com.bank.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StockOrderNotificationTest {

  @Test
  void rejectionExplainsTheReason() {
    assertThat(message(Outcome.REJECTED, StockOrderFailureCode.INSUFFICIENT_FUNDS))
        .isEqualTo(
            "1.500 adet THYAO alım emriniz yapılamadı: bakiyeniz yetersiz."
                + " Hesabınızdan para düşmedi.");
  }

  @ParameterizedTest
  @EnumSource(StockOrderFailureCode.class)
  void messageNeverShowsTechnicalCodes(StockOrderFailureCode code) {
    assertThat(message(Outcome.FAILED, code)).doesNotContain(code.name());
  }

  @Test
  void failureCodeMustMatchTheOutcome() {
    assertThatIllegalArgumentException().isThrownBy(() -> message(Outcome.REJECTED, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> message(Outcome.COMPLETED, StockOrderFailureCode.STOCK_REJECTED));
  }

  private static String message(Outcome outcome, StockOrderFailureCode failureCode) {
    return new StockOrderNotification(
            UUID.randomUUID(),
            new Iban("TR060006200000000000001001"),
            new Symbol("THYAO"),
            1500,
            Amount.parse("100.00"),
            Amount.parse("150000.00"),
            outcome,
            failureCode)
        .message();
  }
}
