package com.bank.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NotificationTest {

  @Test
  void rejectionExplainsTheReason() {
    assertThat(message(new TransferResult(Outcome.REJECTED, FailureCode.INSUFFICIENT_FUNDS)))
        .isEqualTo(
            "TR54 **** 2001 hesabına 1.250,00 TL FAST havaleniz yapılamadı:"
                + " bakiyeniz yetersiz. Hesabınızdan para düşmedi.");
  }

  @ParameterizedTest
  @EnumSource(FailureCode.class)
  void messageNeverShowsTechnicalCodesOrTheBlacklist(FailureCode code) {
    assertThat(message(new TransferResult(Outcome.FAILED, code)))
        .doesNotContain(code.name())
        .doesNotContainIgnoringCase("kara liste");
  }

  private static String message(TransferResult result) {
    return new Notification(
            UUID.randomUUID(),
            new Iban("TR060006200000000000001001"),
            new Iban("TR540006400000000000002001"),
            Amount.parse("1250.00"),
            result)
        .message();
  }
}
