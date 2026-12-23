package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.TransferStatus;
import java.util.Set;

/** İşlemin neden yapılmadığı; müşterinin göreceği durum ve kod. */
record Refusal(TransferStatus status, FailureCode code) {

  static Refusal failed(FailureCode code) {
    return new Refusal(TransferStatus.FAILED, code);
  }

  /** Sözleşmede tanımlı olmayan ret bizim hatamızdır. */
  static Refusal of(StepResult result, Set<FailureCode> codesOfStep) {
    return result
        .businessRejection(codesOfStep)
        .map(code -> new Refusal(TransferStatus.REJECTED, code))
        .orElse(failed(FailureCode.INTERNAL_ERROR));
  }
}
