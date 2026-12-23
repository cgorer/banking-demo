package com.bank.transfer.workflow;

import com.bank.transfer.client.AccountClient;
import com.bank.transfer.client.FastGatewayClient;
import com.bank.transfer.client.FraudClient;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.persistence.TransferRepository;
import io.temporal.spring.boot.ActivityImpl;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
@ActivityImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
class ParticipantActivitiesImpl implements ParticipantActivities, PaymentActivities {

  private final TransferRepository transfers;
  private final FraudClient fraud;
  private final AccountClient account;
  private final FastGatewayClient fast;

  ParticipantActivitiesImpl(
      TransferRepository transfers,
      FraudClient fraud,
      AccountClient account,
      FastGatewayClient fast) {
    this.transfers = transfers;
    this.fraud = fraud;
    this.account = account;
    this.fast = fast;
  }

  @Override
  public StepResult checkFraud(UUID transferId) {
    return StepResult.of(fraud.check(transferId, get(transferId).order()));
  }

  @Override
  public StepResult placeHold(UUID transferId) {
    var order = get(transferId).order();
    return StepResult.of(account.hold(transferId, order.senderIban(), order.amount()));
  }

  @Override
  public StepResult sendPayment(UUID transferId) {
    return StepResult.of(fast.send(transferId, get(transferId).order()));
  }

  @Override
  public StepResult resolvePayment(UUID transferId) {
    return StepResult.resolved(fast.query(transferId), () -> sendPayment(transferId), REJECTIONS);
  }

  @Override
  public StepResult captureHold(UUID transferId) {
    return StepResult.of(account.capture(transferId));
  }

  @Override
  public StepResult releaseHold(UUID transferId) {
    return StepResult.of(account.release(transferId));
  }

  @Override
  public StepResult notifyCustomer(UUID transferId) {
    transfers.addMissingEvent(transferId);
    return StepResult.success();
  }

  private Transfer get(UUID transferId) {
    return transfers.find(transferId).orElseThrow();
  }
}
