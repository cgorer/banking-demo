package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.failure.ActivityFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Fraud kontrolü, bloke, FAST ödemesi (pivot), capture ve sonuç (SPEC 4.2). Fraud'dan sonrasının
 * kuralları {@link HoldSaga}'dadır. Workflow'un başarısız kapanması, havalenin insan incelemesi
 * beklediği anlamına gelir.
 *
 * <p>Aynı geçmişle her zaman aynı kararı vermelidir: burada saat, rastgelelik, HTTP ve veritabanı
 * kullanılmaz.
 */
@WorkflowImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
public class TransferWorkflowImpl implements TransferWorkflow {

  private static final Set<FailureCode> FRAUD_REJECTIONS =
      Set.of(FailureCode.FRAUD_LIMIT_EXCEEDED, FailureCode.FRAUD_BLACKLISTED);

  private final ParticipantActivities checks =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.CHECK);
  private final ParticipantActivities notifications =
      Workflow.newActivityStub(ParticipantActivities.class, RetryPolicies.NOTIFICATION);
  private final PaymentActivities payments =
      Workflow.newActivityStub(PaymentActivities.class, RetryPolicies.PIVOT);
  private final PaymentActivities uncertainPayments =
      Workflow.newActivityStub(PaymentActivities.class, RetryPolicies.PIVOT_RESOLUTION);
  private final PaymentActivities uncertainPaymentsAfterAlert =
      Workflow.newActivityStub(PaymentActivities.class, RetryPolicies.PIVOT_RESOLUTION_AFTER_ALERT);
  private final TransferRecordActivities transferRecord =
      Workflow.newActivityStub(TransferRecordActivities.class, RetryPolicies.OUTCOME_RECORD);

  private final HoldSaga saga =
      new HoldSaga(
          checks::placeHold,
          new HoldSaga.Pivot(
              "FAST",
              payments::sendPayment,
              uncertainPayments::resolvePayment,
              uncertainPaymentsAfterAlert::resolvePayment,
              PaymentActivities.REJECTIONS,
              FailureCode.FAST_UNAVAILABLE),
          transferRecord);

  @Override
  public void run(UUID transferId) {
    saga.reviewOnFailure(
        transferId,
        () -> finish(transferId, checkFraud(transferId).or(() -> saga.moveMoney(transferId))));
  }

  private Optional<Refusal> checkFraud(UUID transferId) {
    StepResult check;
    try {
      check = checks.checkFraud(transferId);
    } catch (ActivityFailure e) {
      return Optional.of(Refusal.failed(FailureCode.FRAUD_UNAVAILABLE));
    }
    return check.succeeded() ? Optional.empty() : Optional.of(Refusal.of(check, FRAUD_REJECTIONS));
  }

  /**
   * Son adım sonucun yazılmasıdır; bildirim, onunla birlikte yazılan olaydan doğar (SPEC 18.3.6).
   * Sonucu eski kodla yazılmış havale ise geçmişindeki bildirim adımlarıyla biter. Sürüm bu yüzden
   * sonuçtan önce sorulur.
   */
  private void finish(UUID transferId, Optional<Refusal> refusal) {
    var version = Workflow.getVersion("bildirim-olaydan", Workflow.DEFAULT_VERSION, 1);
    saga.recordOutcome(transferId, refusal);
    if (version == Workflow.DEFAULT_VERSION) {
      notifyCustomer(transferId);
    }
  }

  /** Yalnızca eski havaleler için. */
  private void notifyCustomer(UUID transferId) {
    boolean notified;
    try {
      notified = notifications.notifyCustomer(transferId).succeeded();
    } catch (ActivityFailure e) {
      notified = false;
    }
    if (notified) {
      transferRecord.markNotified(transferId);
    } else {
      transferRecord.markNotificationFailed(transferId);
    }
  }
}
