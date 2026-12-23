package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.TransferStatus;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Havale ile hisse emrinin ortak kısmı: bloke, pivot, capture; tekrarlar, telafi ve inceleme (SPEC
 * 4.2, SPEC-temporal 3.3-3.6). Workflow içinde çalışır: aynı geçmişle her zaman aynı kararı
 * vermelidir. Buradaki değişiklik süren havaleleri de etkiler ({@code histories/README.md}).
 */
final class HoldSaga {

  private static final Set<FailureCode> HOLD_REJECTIONS =
      Set.of(FailureCode.INSUFFICIENT_FUNDS, FailureCode.ACCOUNT_NOT_FOUND);

  /**
   * Geri alınamayan adım: FAST ödemesi ya da hisse emri.
   *
   * @param send tek deneme; Temporal kendiliğinden tekrarlamaz
   * @param resolve belirsiz bir gönderimin kesin sonucunu bulana kadar, uyarıya dek dener
   * @param resolveAfterAlert aynısı, uyarıdan sonra sınırsız
   * @param rejections release'e izin veren kesin retler
   * @param unavailable hiçbir deneme işlenmediyse müşterinin göreceği kod
   */
  record Pivot(
      String name,
      Function<UUID, StepResult> send,
      Function<UUID, StepResult> resolve,
      Function<UUID, StepResult> resolveAfterAlert,
      Set<FailureCode> rejections,
      FailureCode unavailable) {}

  private final ParticipantActivities holds =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.HOLD_CHANGE);
  private final ParticipantActivities holdsAfterAlert =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.HOLD_CHANGE_AFTER_ALERT);

  private final Function<UUID, StepResult> placeHold;
  private final Pivot pivot;
  private final OutcomeActivities outcome;

  HoldSaga(Function<UUID, StepResult> placeHold, Pivot pivot, OutcomeActivities outcome) {
    this.placeHold = placeHold;
    this.pivot = pivot;
    this.outcome = outcome;
  }

  /** İlerleyemeyen işlem işaretlenir ve workflow başarısız kapanır; bir insan bakmalıdır. */
  void reviewOnFailure(UUID id, Runnable steps) {
    try {
      steps.run();
    } catch (ActivityFailure | ApplicationFailure e) {
      outcome.requireAttention(id);
      throw e;
    }
  }

  /**
   * @return para hesaptan düştüyse boş; dolu dönerse geride bloke kalmamıştır
   */
  Optional<Refusal> moveMoney(UUID id) {
    var refusal = placeHold(id).or(() -> passPivot(id));
    if (refusal.isEmpty()) {
      capture(id);
    }
    return refusal;
  }

  void recordOutcome(UUID id, Optional<Refusal> refusal) {
    if (refusal.isEmpty()) {
      outcome.complete(id);
    } else if (refusal.get().status() == TransferStatus.REJECTED) {
      outcome.reject(id, refusal.get().code());
    } else {
      outcome.fail(id, refusal.get().code());
    }
  }

  private Optional<Refusal> placeHold(UUID id) {
    StepResult hold;
    try {
      hold = placeHold.apply(id);
    } catch (ActivityFailure e) {
      release(id); // Cevabı kaybolan bir deneme bloke koymuş olabilir.
      return Optional.of(Refusal.failed(FailureCode.ACCOUNT_UNAVAILABLE));
    }
    if (hold.succeeded()) {
      return Optional.empty();
    }
    if (hold.conflicted()) {
      throw needsReview("Bloke", hold);
    }
    var refusal = Refusal.of(hold, HOLD_REJECTIONS);
    if (refusal.status() == TransferStatus.FAILED) {
      release(id); // Aynı nedenle: önceki deneme bloke koymuş olabilir.
    }
    return Optional.of(refusal);
  }

  /** Release'e yalnızca karşı tarafın kesin reddi ya da hiç işlenmemiş denemeler izin verir. */
  private Optional<Refusal> passPivot(UUID id) {
    var answer = sendUntilProcessed(id);
    if (answer.isEmpty()) {
      release(id);
      return Optional.of(Refusal.failed(pivot.unavailable()));
    }
    var result = answer.get();
    if (result.succeeded()) {
      return Optional.empty();
    }
    var refusal = Refusal.of(result, pivot.rejections());
    if (refusal.status() == TransferStatus.FAILED) {
      throw needsReview(pivot.name(), result);
    }
    release(id);
    return Optional.of(refusal);
  }

  /**
   * Zaman aşımı ve çökme dahil, "işlenmedi" dışındaki her hata belirsizliktir. İlk belirsizlikten
   * sonra bu döngüye dönülmez; böylece boş cevap, yani release izni, bir belirsizliği gizleyemez.
   *
   * @return karşı tarafın kesin cevabı; hiçbir deneme işlenmediyse boş
   */
  private Optional<StepResult> sendUntilProcessed(UUID id) {
    var waits = RetryPolicies.PIVOT_WAITS.iterator();
    while (true) {
      try {
        return Optional.of(pivot.send().apply(id));
      } catch (ActivityFailure e) {
        if (!wasNotProcessed(e)) {
          return Optional.of(
              persistently(
                  id, () -> pivot.resolve().apply(id), () -> pivot.resolveAfterAlert().apply(id)));
        }
      }
      if (!waits.hasNext()) {
        return Optional.empty();
      }
      Workflow.sleep(waits.next());
    }
  }

  private static boolean wasNotProcessed(ActivityFailure failure) {
    return failure.getCause() instanceof ApplicationFailure cause
        && cause.getType().equals(StepResult.NOT_PROCESSED);
  }

  private void capture(UUID id) {
    var capture =
        persistently(id, () -> holds.captureHold(id), () -> holdsAfterAlert.captureHold(id));
    if (!capture.succeeded()) {
      throw needsReview("Capture", capture);
    }
  }

  private void release(UUID id) {
    var release =
        persistently(id, () -> holds.releaseHold(id), () -> holdsAfterAlert.releaseHold(id));
    if (!release.succeeded()) {
      throw needsReview("Release", release);
    }
  }

  /**
   * Vazgeçilemeyen adım: 10. başarısız denemede bir kez uyarır, sonra cevap gelene kadar sürdürür
   * (SPEC-temporal 3.5).
   */
  private StepResult persistently(
      UUID id, Supplier<StepResult> untilAlert, Supplier<StepResult> afterAlert) {
    try {
      return untilAlert.get();
    } catch (ActivityFailure e) {
      outcome.requireAttention(id);
      Workflow.sleep(RetryPolicies.WAIT_AFTER_ALERT);
      return afterAlert.get();
    }
  }

  private static ApplicationFailure needsReview(String step, StepResult result) {
    return ApplicationFailure.newFailure(
        "%s: HTTP %d %s".formatted(step, result.rejectionStatus(), result.rejectionCode()),
        "UNEXPECTED_REJECTION");
  }
}
