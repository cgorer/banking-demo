package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Adımların sırası ve kesin retlerden sonraki yol (SPEC 4.2). Geçici ve belirsiz hatalar ele
 * alınana kadar (#14-#16) havaleyi incelemeye bırakır: bloke kaldırılmaz, ödeme yinelenmez.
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
  private static final Set<FailureCode> PAYMENT_REJECTIONS =
      Set.of(FailureCode.RECEIVER_ACCOUNT_CLOSED, FailureCode.FAST_REJECTED);

  // Temporal'ın varsayılanı sınırsız tekrardır; her activity'nin sınırı açıkça yazılır.
  private static final RetryOptions SINGLE_ATTEMPT =
      RetryOptions.newBuilder().setMaximumAttempts(1).build();

  private final ParticipantActivities participants =
      Workflow.newActivityStub(ParticipantActivities.class, singleAttempt(Duration.ofSeconds(5)));

  private final PaymentActivities payments =
      Workflow.newActivityStub(PaymentActivities.class, singleAttempt(Duration.ofSeconds(8)));

  private final TransferRecordActivities transferRecord =
      Workflow.newActivityStub(
          TransferRecordActivities.class,
          ActivityOptions.newBuilder()
              .setStartToCloseTimeout(Duration.ofSeconds(5))
              .setRetryOptions(
                  RetryOptions.newBuilder()
                      .setInitialInterval(Duration.ofSeconds(1))
                      .setBackoffCoefficient(2)
                      .setMaximumInterval(Duration.ofMinutes(1))
                      .build())
              .build());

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
    var fraudCheck = participants.checkFraud(transferId);
    if (!fraudCheck.succeeded()) {
      finishUnsuccessfully(transferId, fraudCheck.businessRejection(FRAUD_REJECTIONS));
      return;
    }

    var hold = participants.placeHold(transferId);
    if (!hold.succeeded()) {
      if (hold.conflicted()) {
        throw needsReview("Bloke", hold);
      }
      var rejection = hold.businessRejection(HOLD_REJECTIONS);
      if (rejection.isEmpty()) {
        release(transferId); // Önceki belirsiz bir deneme bloke koymuş olabilir.
      }
      finishUnsuccessfully(transferId, rejection);
      return;
    }

    var payment = sendPayment(transferId);
    if (payment.isPresent()) {
      release(transferId);
      finishUnsuccessfully(transferId, payment);
      return;
    }

    var capture = participants.captureHold(transferId);
    if (!capture.succeeded()) {
      throw needsReview("Capture", capture);
    }
    transferRecord.complete(transferId);
    notifyCustomer(transferId);
  }

  /**
   * @return karşı bankanın ret nedeni; ödemeyi kabul ettiyse boş. Başka her cevap incelemeye gider,
   *     çünkü release'e yalnızca kesin ret izin verir (SPEC 4.2).
   */
  private Optional<FailureCode> sendPayment(UUID transferId) {
    var payment = payments.sendPayment(transferId);
    if (payment.succeeded()) {
      return Optional.empty();
    }
    var rejection = payment.businessRejection(PAYMENT_REJECTIONS);
    if (rejection.isEmpty()) {
      throw needsReview("FAST", payment);
    }
    return rejection;
  }

  private void release(UUID transferId) {
    var release = participants.releaseHold(transferId);
    if (!release.succeeded()) {
      throw needsReview("Release", release);
    }
  }

  /** Para düşmedi ve bloke yok. İş reddi yoksa neden bizim hatamızdır. */
  private void finishUnsuccessfully(UUID transferId, Optional<FailureCode> rejection) {
    if (rejection.isPresent()) {
      transferRecord.reject(transferId, rejection.get());
    } else {
      transferRecord.fail(transferId, FailureCode.INTERNAL_ERROR);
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

  private static ActivityOptions singleAttempt(Duration startToClose) {
    return ActivityOptions.newBuilder()
        .setStartToCloseTimeout(startToClose)
        .setRetryOptions(SINGLE_ATTEMPT)
        .build();
  }
}
