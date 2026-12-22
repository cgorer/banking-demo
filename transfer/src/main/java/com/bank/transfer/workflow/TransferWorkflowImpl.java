package com.bank.transfer.workflow;

import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.UUID;

/**
 * Adımların sırası (SPEC 3.1). Hata yolları eklenene kadar (#13-#16) başarılı olmayan her adım
 * havaleyi incelemeye bırakır: bloke kaldırılmaz, ödeme yinelenmez.
 *
 * <p>Aynı geçmişle her zaman aynı kararı vermelidir: burada saat, rastgelelik, HTTP ve veritabanı
 * kullanılmaz.
 */
@WorkflowImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
public class TransferWorkflowImpl implements TransferWorkflow {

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
      requireSuccess(participants.checkFraud(transferId));
      requireSuccess(participants.placeHold(transferId));
      requireSuccess(payments.sendPayment(transferId));
      requireSuccess(participants.captureHold(transferId));
      transferRecord.complete(transferId);
      requireSuccess(participants.notifyCustomer(transferId));
      transferRecord.markNotified(transferId);
    } catch (ActivityFailure | ApplicationFailure e) {
      transferRecord.requireAttention(transferId);
      throw e;
    }
  }

  private static void requireSuccess(StepResult result) {
    if (result.rejectionCode() != null) {
      throw ApplicationFailure.newFailure("Reddedildi: " + result.rejectionCode(), "REJECTED");
    }
  }

  private static ActivityOptions singleAttempt(Duration startToClose) {
    return ActivityOptions.newBuilder()
        .setStartToCloseTimeout(startToClose)
        .setRetryOptions(SINGLE_ATTEMPT)
        .build();
  }
}
