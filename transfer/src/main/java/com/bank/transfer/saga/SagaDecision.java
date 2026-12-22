package com.bank.transfer.saga;

import com.bank.transfer.domain.SagaStep;

/** Bir denemenin sonucuna göre saga'da ne değişeceği. */
sealed interface SagaDecision {

  SagaStep nextStep();

  record MoveTo(SagaStep nextStep) implements SagaDecision {}

  /** Para düştü: müşteri sonucu hemen görür, bildirim ayrıca gider. */
  record Complete() implements SagaDecision {
    @Override
    public SagaStep nextStep() {
      return SagaStep.NOTIFY;
    }
  }

  /** Bildirim gönderildi, yapılacak iş kalmadı. */
  record Finish() implements SagaDecision {
    @Override
    public SagaStep nextStep() {
      return SagaStep.DONE;
    }
  }

  record ManualReview(String reason) implements SagaDecision {
    @Override
    public SagaStep nextStep() {
      return SagaStep.MANUAL_REVIEW;
    }
  }
}
