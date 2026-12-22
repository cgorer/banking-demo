package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import java.util.Optional;
import java.util.Set;

/**
 * Katılımcının kesin cevabı. Geçici ve belirsiz hatalar burada değil, istisna olarak döner.
 *
 * @param rejectionStatus reddin HTTP durumu; adım başarılıysa {@code null}
 * @param rejectionCode ret kodu; adım başarılıysa {@code null}
 */
public record StepResult(Integer rejectionStatus, String rejectionCode) {

  private static final int CONFLICT = 409;
  private static final int UNPROCESSABLE = 422;

  static StepResult success() {
    return new StepResult(null, null);
  }

  /** Karşı bankanın önceki bir gönderim için sakladığı ret; gönderime verilen cevapla aynıdır. */
  static StepResult storedRejection(String code) {
    return new StepResult(UNPROCESSABLE, code);
  }

  boolean succeeded() {
    return rejectionStatus == null;
  }

  /** Aynı havale için farklı içerik ya da durum; iş reddi değil, tutarsızlıktır (SPEC 4.1). */
  boolean conflicted() {
    return !succeeded() && rejectionStatus == CONFLICT;
  }

  /** Yalnızca sözleşmede bu adım için tanımlı ret; diğer bütün 4xx'ler bizim hatamızdır. */
  Optional<FailureCode> businessRejection(Set<FailureCode> codesOfStep) {
    if (succeeded() || rejectionStatus != UNPROCESSABLE) {
      return Optional.empty();
    }
    return codesOfStep.stream().filter(code -> code.name().equals(rejectionCode)).findFirst();
  }
}
