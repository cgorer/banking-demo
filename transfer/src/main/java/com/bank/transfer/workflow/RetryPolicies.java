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

  private static final Duration LONGEST_WAIT = Duration.ofMinutes(5);

  /**
   * Vazgeçilmeyen adımların (capture, release, belirsiz pivot) uyarıdan önceki 10 denemesi: 2
   * sn'den 5 dk'ya büyüyen aralıklarla, yaklaşık 14 dakika.
   */
  static final ActivityOptions HOLD_CHANGE = untilAlert(Duration.ofSeconds(5));

  static final ActivityOptions PIVOT_RESOLUTION = untilAlert(Duration.ofSeconds(15));

  /** Aynı adımların uyarıdan sonraki denemeleri: 5 dk arayla, kesin cevap gelene kadar. */
  static final ActivityOptions HOLD_CHANGE_AFTER_ALERT = afterAlert(Duration.ofSeconds(5));

  static final ActivityOptions PIVOT_RESOLUTION_AFTER_ALERT = afterAlert(Duration.ofSeconds(15));

  /** Uyarı ile sonraki deneme arasındaki bekleme; aralık uyarı yüzünden kısalmaz. */
  static final Duration WAIT_AFTER_ALERT = LONGEST_WAIT;

  /** Yalnızca eski havalelerin bildirim adımı. */
  static final ActivityOptions NOTIFICATION =
      options(
          Duration.ofSeconds(5),
          backoff(Duration.ofSeconds(1)).setMaximumInterval(LONGEST_WAIT).setMaximumAttempts(10));

  /**
   * Temporal pivotu (FAST gönderimi, hisse emri) asla kendisi tekrarlamaz (SPEC-temporal 3.4).
   * Tekrara, önceki denemenin sonucuna bakarak workflow karar verir.
   */
  static final ActivityOptions PIVOT = singleAttempt(Duration.ofSeconds(8));

  /** Pivot denemeleri arasındaki beklemeler; ilkiyle birlikte 5 deneme eder. */
  static final List<Duration> PIVOT_WAITS =
      List.of(
          Duration.ofSeconds(2),
          Duration.ofSeconds(4),
          Duration.ofSeconds(8),
          Duration.ofSeconds(16));

  /** Müşterinin gördüğü durumun yazılması; başarana kadar denenir. */
  static final ActivityOptions OUTCOME_RECORD =
      options(
          Duration.ofSeconds(5),
          backoff(Duration.ofSeconds(1)).setMaximumInterval(Duration.ofMinutes(1)));

  private RetryPolicies() {}

  private static RetryOptions.Builder backoff(Duration firstWait) {
    return RetryOptions.newBuilder().setInitialInterval(firstWait).setBackoffCoefficient(2);
  }

  private static ActivityOptions untilAlert(Duration startToClose) {
    return options(
        startToClose,
        backoff(Duration.ofSeconds(2)).setMaximumInterval(LONGEST_WAIT).setMaximumAttempts(10));
  }

  private static ActivityOptions afterAlert(Duration startToClose) {
    return options(startToClose, backoff(LONGEST_WAIT).setMaximumInterval(LONGEST_WAIT));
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
