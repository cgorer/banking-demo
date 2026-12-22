package com.bank.transfer.saga;

import com.bank.transfer.client.CallOutcome;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.SagaStep;
import com.bank.transfer.saga.SagaDecision.Complete;
import com.bank.transfer.saga.SagaDecision.Finish;
import com.bank.transfer.saga.SagaDecision.ManualReview;
import com.bank.transfer.saga.SagaDecision.MoveTo;

/**
 * Karar tablosu (SPEC 4.2); saf fonksiyondur. Şimdilik yalnızca başarı ilerletir: ret, tekrar ve
 * belirsizlik yolları eklenene kadar diğer her sonuç saga'yı durdurur. Durmak güvenlidir; bloke
 * kalkmaz ve ödeme ikinci kez gönderilmez.
 */
final class SagaDecider {

  private SagaDecider() {}

  static SagaDecision decide(SagaStep step, CallOutcome outcome) {
    return switch (outcome) {
      case Success() -> afterSuccess(step);
      case Rejected(var code) -> new ManualReview("Reddedildi: " + code);
      case NotProcessed(var reason) -> new ManualReview("İşlenmedi: " + reason);
      case Unknown(var reason) -> new ManualReview("Sonuç belirsiz: " + reason);
    };
  }

  private static SagaDecision afterSuccess(SagaStep step) {
    return switch (step) {
      case FRAUD_CHECK -> new MoveTo(SagaStep.HOLD);
      case HOLD -> new MoveTo(SagaStep.FAST_SEND);
      case FAST_SEND -> new MoveTo(SagaStep.CAPTURE);
      case CAPTURE -> new Complete();
      case NOTIFY -> new Finish();
      case DONE, MANUAL_REVIEW ->
          throw new IllegalArgumentException("Çağrısı olmayan adım: " + step);
    };
  }
}
