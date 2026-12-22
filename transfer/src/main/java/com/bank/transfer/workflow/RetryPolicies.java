package com.bank.transfer.workflow;

import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import java.time.Duration;
import java.util.List;

/**
 * Deneme süreleri, beklemeler ve deneme sayıları (SPEC-temporal 3.3). Temporal'ın varsayılanı
 * sınırsız tekrardır; bu yüzden her activity'nin sınırı burada açıkça yazılır.
 */
final class RetryPolicies {

  /** Fraud ve bloke: 1, 2, 4 sn arayla 4 deneme. */
  static final ActivityOptions CHECK =
      options(Duration.ofSeconds(5), backoff(Duration.ofSeconds(1)).setMaximumAttempts(4));

  /** Capture, release ve bildirim; kendi tekrarları #16'da gelir. */
  static final ActivityOptions SINGLE_ATTEMPT = singleAttempt(Duration.ofSeconds(5));

  /**
   * Temporal FAST gönderimini asla kendisi tekrarlamaz (SPEC-temporal 3.4). Tekrara, önceki
   * denemenin sonucuna bakarak workflow karar verir.
   */
  static final ActivityOptions PAYMENT = singleAttempt(Duration.ofSeconds(8));

  /** FAST sonucunu öğrenme: 2 sn'den 5 dk'ya büyüyen aralıklarla, kesin cevap gelene kadar. */
  static final ActivityOptions PAYMENT_RESOLUTION =
      options(
          Duration.ofSeconds(15),
          backoff(Duration.ofSeconds(2)).setMaximumInterval(Duration.ofMinutes(5)));

  /** FAST gönderimleri arasındaki beklemeler; ilk gönderimle birlikte 5 deneme eder. */
  static final List<Duration> PAYMENT_WAITS =
      List.of(
          Duration.ofSeconds(2),
          Duration.ofSeconds(4),
          Duration.ofSeconds(8),
          Duration.ofSeconds(16));

  /** Müşterinin gördüğü durumun yazılması; başarana kadar denenir. */
  static final ActivityOptions TRANSFER_RECORD =
      options(
          Duration.ofSeconds(5),
          backoff(Duration.ofSeconds(1)).setMaximumInterval(Duration.ofMinutes(1)));

  private RetryPolicies() {}

  private static RetryOptions.Builder backoff(Duration firstWait) {
    return RetryOptions.newBuilder().setInitialInterval(firstWait).setBackoffCoefficient(2);
  }

  private static ActivityOptions singleAttempt(Duration startToClose) {
    return options(startToClose, RetryOptions.newBuilder().setMaximumAttempts(1));
  }

  private static ActivityOptions options(Duration startToClose, RetryOptions.Builder retry) {
    return ActivityOptions.newBuilder()
        .setStartToCloseTimeout(startToClose)
        .setRetryOptions(retry.build())
        .build();
  }
}
