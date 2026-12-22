package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.TransferStatus;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Adımların sırası, geçici ve belirsiz hatalar ve kesin retlerden sonraki yol (SPEC 4.2). Capture,
 * release ve bildirim hataları ele alınana kadar (#16) havaleyi incelemeye bırakır.
 *
 * <p>Aynı geçmişle her zaman aynı kararı vermelidir: burada saat, rastgelelik, HTTP ve veritabanı
 * kullanılmaz.
 */
@WorkflowImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
public class TransferWorkflowImpl implements TransferWorkflow {

  private static final Set<FailureCode> FRAUD_REJECTIONS =
      Set.of(FailureCode.FRAUD_LIMIT_EXCEEDED, FailureCode.FRAUD_BLACKLISTED);
  private static final Set<FailureCode> HOLD_REJECTIONS =
      Set.of(FailureCode.INSUFFICIENT_FUNDS, FailureCode.ACCOUNT_NOT_FOUND);

  private final ParticipantActivities checks =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.CHECK);
  private final ParticipantActivities participants =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.SINGLE_ATTEMPT);
  private final PaymentActivities payments =
      Workflow.newActivityStub(PaymentActivities.class, RetryPolicies.PAYMENT);
  private final PaymentActivities uncertainPayments =
      Workflow.newActivityStub(PaymentActivities.class, RetryPolicies.PAYMENT_RESOLUTION);
  private final TransferRecordActivities transferRecord =
      Workflow.newActivityStub(TransferRecordActivities.class, RetryPolicies.TRANSFER_RECORD);

  @Override
  public void run(UUID transferId) {
    try {
      transfer(transferId);
    } catch (ActivityFailure | ApplicationFailure e) {
      transferRecord.requireAttention(transferId);
      throw e;
    }
  }

  private void transfer(UUID transferId) {
    var refusal =
        checkFraud(transferId).or(() -> placeHold(transferId)).or(() -> sendPayment(transferId));
    if (refusal.isPresent()) {
      finishUnsuccessfully(transferId, refusal.get());
      return;
    }

    var capture = participants.captureHold(transferId);
    if (!capture.succeeded()) {
      throw needsReview("Capture", capture);
    }
    transferRecord.complete(transferId);
    notifyCustomer(transferId);
  }

  /** Bu ve sonraki iki adım, havale sürüyorsa boş döner. Dolu dönerse geride bloke kalmamıştır. */
  private Optional<Refusal> checkFraud(UUID transferId) {
    StepResult check;
    try {
      check = checks.checkFraud(transferId);
    } catch (ActivityFailure e) {
      return Optional.of(Refusal.failed(FailureCode.FRAUD_UNAVAILABLE));
    }
    return check.succeeded() ? Optional.empty() : Optional.of(refusalOf(check, FRAUD_REJECTIONS));
  }

  private Optional<Refusal> placeHold(UUID transferId) {
    StepResult hold;
    try {
      hold = checks.placeHold(transferId);
    } catch (ActivityFailure e) {
      release(transferId); // Cevabı kaybolan bir deneme bloke koymuş olabilir.
      return Optional.of(Refusal.failed(FailureCode.ACCOUNT_UNAVAILABLE));
    }
    if (hold.succeeded()) {
      return Optional.empty();
    }
    if (hold.conflicted()) {
      throw needsReview("Bloke", hold);
    }
    var refusal = refusalOf(hold, HOLD_REJECTIONS);
    if (refusal.status() == TransferStatus.FAILED) {
      release(transferId); // Aynı nedenle: önceki deneme bloke koymuş olabilir.
    }
    return Optional.of(refusal);
  }

  /** Release'e yalnızca karşı bankanın kesin reddi ya da hiç işlenmemiş denemeler izin verir. */
  private Optional<Refusal> sendPayment(UUID transferId) {
    var answer = sendUntilProcessed(transferId);
    if (answer.isEmpty()) {
      release(transferId);
      return Optional.of(Refusal.failed(FailureCode.FAST_UNAVAILABLE));
    }
    var payment = answer.get();
    if (payment.succeeded()) {
      return Optional.empty();
    }
    var refusal = refusalOf(payment, PaymentActivities.REJECTIONS);
    if (refusal.status() == TransferStatus.FAILED) {
      throw needsReview("FAST", payment);
    }
    release(transferId);
    return Optional.of(refusal);
  }

  /**
   * Zaman aşımı ve çökme dahil, "işlenmedi" dışındaki her hata belirsizliktir. İlk belirsizlikten
   * sonra bu döngüye dönülmez; böylece boş cevap, yani release izni, bir belirsizliği gizleyemez.
   *
   * @return karşı bankanın kesin cevabı; hiçbir deneme işlenmediyse boş
   */
  private Optional<StepResult> sendUntilProcessed(UUID transferId) {
    var waits = RetryPolicies.PAYMENT_WAITS.iterator();
    while (true) {
      try {
        return Optional.of(payments.sendPayment(transferId));
      } catch (ActivityFailure e) {
        if (!wasNotProcessed(e)) {
          return Optional.of(uncertainPayments.resolvePayment(transferId));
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
        && cause.getType().equals(PaymentActivities.NOT_PROCESSED);
  }

  private void release(UUID transferId) {
    var release = participants.releaseHold(transferId);
    if (!release.succeeded()) {
      throw needsReview("Release", release);
    }
  }

  /** Sözleşmede tanımlı olmayan ret bizim hatamızdır. */
  private static Refusal refusalOf(StepResult result, Set<FailureCode> codesOfStep) {
    return result
        .businessRejection(codesOfStep)
        .map(code -> new Refusal(TransferStatus.REJECTED, code))
        .orElse(Refusal.failed(FailureCode.INTERNAL_ERROR));
  }

  private void finishUnsuccessfully(UUID transferId, Refusal refusal) {
    if (refusal.status() == TransferStatus.REJECTED) {
      transferRecord.reject(transferId, refusal.code());
    } else {
      transferRecord.fail(transferId, refusal.code());
    }
    notifyCustomer(transferId);
  }

  private void notifyCustomer(UUID transferId) {
    var notification = participants.notifyCustomer(transferId);
    if (!notification.succeeded()) {
      throw needsReview("Bildirim", notification);
    }
    transferRecord.markNotified(transferId);
  }

  private static ApplicationFailure needsReview(String step, StepResult result) {
    return ApplicationFailure.newFailure(
        "%s: HTTP %d %s".formatted(step, result.rejectionStatus(), result.rejectionCode()),
        "UNEXPECTED_REJECTION");
  }

  /** Havalenin neden yapılmadığı; müşterinin göreceği durum ve kod. */
  private record Refusal(TransferStatus status, FailureCode code) {
    static Refusal failed(FailureCode code) {
      return new Refusal(TransferStatus.FAILED, code);
    }
  }
}
