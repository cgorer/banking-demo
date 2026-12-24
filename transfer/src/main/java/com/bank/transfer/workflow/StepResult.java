package com.bank.transfer.workflow;

import com.bank.transfer.client.CallOutcome;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.client.DecisionLookup;
import com.bank.transfer.domain.FailureCode;
import io.temporal.failure.ApplicationFailure;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Katılımcının kesin cevabı. Geçici ve belirsiz hatalar burada değil, istisna olarak döner.
 *
 * @param rejectionStatus reddin HTTP durumu; adım başarılıysa {@code null}
 * @param rejectionCode ret kodu; adım başarılıysa {@code null}
 */
public record StepResult(Integer rejectionStatus, String rejectionCode) {

  private static final int CONFLICT = 409;
  private static final int UNPROCESSABLE = 422;

  /** İsteğin karşı tarafta kesinlikle işlenmediğini bildiren hatanın türü. */
  static final String NOT_PROCESSED = "NOT_PROCESSED";

  private static final String UNKNOWN = "UNKNOWN";

  /** Kesin olmayan sonuç istisnadır; yeniden denenip denenmeyeceğini türü belirler. */
  static StepResult of(CallOutcome outcome) {
    return switch (outcome) {
      case Success() -> success();
      case Rejected(var status, var code) -> new StepResult(status, code);
      case NotProcessed(var reason) -> throw ApplicationFailure.newFailure(reason, NOT_PROCESSED);
      case Unknown(var reason) -> throw ApplicationFailure.newFailure(reason, UNKNOWN);
    };
  }

  /**
   * Sonucu belirsiz bir gönderimin kesin sonucu: karşı tarafın sakladığı karar, kayıt yoksa yeniden
   * gönderimin cevabı. Yalnızca kabul ya da {@code rejections} ile döner.
   */
  static StepResult resolved(
      DecisionLookup lookup, Supplier<StepResult> sendAgain, Set<FailureCode> rejections) {
    var result =
        switch (lookup) {
          case DecisionLookup.Accepted() -> success();
          case DecisionLookup.Rejected(var code) -> storedRejection(code);
          // İlk istek hâlâ yolda olabilir; aynı kimlik ikinci bir işlem yaratmaz.
          case DecisionLookup.NotFound() -> sendAgain.get();
          case DecisionLookup.NoAnswer(var reason) ->
              throw ApplicationFailure.newFailure(reason, UNKNOWN);
        };
    if (!result.succeeded() && result.businessRejection(rejections).isEmpty()) {
      throw ApplicationFailure.newFailure(
          "Kesin olmayan ret: HTTP %d %s".formatted(result.rejectionStatus, result.rejectionCode),
          UNKNOWN);
    }
    return result;
  }

  static StepResult success() {
    return new StepResult(null, null);
  }

  /** Önceki bir gönderim için saklanan ret, gönderime verilen cevapla aynıdır. */
  private static StepResult storedRejection(String code) {
    return new StepResult(UNPROCESSABLE, code);
  }

  boolean succeeded() {
    return rejectionStatus == null;
  }

  /** Aynı işlem için farklı içerik ya da durum; iş reddi değil, tutarsızlıktır (SPEC 4.1). */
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
