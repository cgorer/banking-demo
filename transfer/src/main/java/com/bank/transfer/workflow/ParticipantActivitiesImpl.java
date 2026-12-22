package com.bank.transfer.workflow;

import com.bank.transfer.client.AccountClient;
import com.bank.transfer.client.CallOutcome;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.client.FastGatewayClient;
import com.bank.transfer.client.FraudClient;
import com.bank.transfer.client.NotificationClient;
import com.bank.transfer.client.PaymentLookup;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.persistence.TransferRepository;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.ActivityImpl;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
@ActivityImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
class ParticipantActivitiesImpl implements ParticipantActivities, PaymentActivities {

  private static final String UNKNOWN = "UNKNOWN";

  private final TransferRepository transfers;
  private final FraudClient fraud;
  private final AccountClient account;
  private final FastGatewayClient fast;
  private final NotificationClient notification;

  ParticipantActivitiesImpl(
      TransferRepository transfers,
      FraudClient fraud,
      AccountClient account,
      FastGatewayClient fast,
      NotificationClient notification) {
    this.transfers = transfers;
    this.fraud = fraud;
    this.account = account;
    this.fast = fast;
    this.notification = notification;
  }

  @Override
  public StepResult checkFraud(UUID transferId) {
    return toResult(fraud.check(transferId, get(transferId).order()));
  }

  @Override
  public StepResult placeHold(UUID transferId) {
    return toResult(account.hold(transferId, get(transferId).order()));
  }

  @Override
  public StepResult sendPayment(UUID transferId) {
    return toResult(fast.send(transferId, get(transferId).order()));
  }

  @Override
  public StepResult resolvePayment(UUID transferId) {
    var result =
        switch (fast.query(transferId)) {
          case PaymentLookup.Accepted() -> StepResult.success();
          case PaymentLookup.Rejected(var code) -> StepResult.storedRejection(code);
          // İlk istek hâlâ yolda olabilir; aynı kimlik ikinci bir ödeme yaratmaz.
          case PaymentLookup.NotFound() -> sendPayment(transferId);
          case PaymentLookup.NoAnswer(var reason) ->
              throw ApplicationFailure.newFailure(reason, UNKNOWN);
        };
    if (!result.succeeded() && result.businessRejection(REJECTIONS).isEmpty()) {
      throw ApplicationFailure.newFailure(
          "Kesin olmayan ret: HTTP %d %s"
              .formatted(result.rejectionStatus(), result.rejectionCode()),
          UNKNOWN);
    }
    return result;
  }

  @Override
  public StepResult captureHold(UUID transferId) {
    return toResult(account.capture(transferId));
  }

  @Override
  public StepResult releaseHold(UUID transferId) {
    return toResult(account.release(transferId));
  }

  @Override
  public StepResult notifyCustomer(UUID transferId) {
    return toResult(notification.send(get(transferId)));
  }

  private Transfer get(UUID transferId) {
    return transfers.find(transferId).orElseThrow();
  }

  private static StepResult toResult(CallOutcome outcome) {
    return switch (outcome) {
      case Success() -> StepResult.success();
      case Rejected(var status, var code) -> new StepResult(status, code);
      case NotProcessed(var reason) -> throw ApplicationFailure.newFailure(reason, NOT_PROCESSED);
      case Unknown(var reason) -> throw ApplicationFailure.newFailure(reason, UNKNOWN);
    };
  }
}
