package com.bank.transfer.saga;

import com.bank.transfer.client.AccountClient;
import com.bank.transfer.client.CallOutcome;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.client.FastGatewayClient;
import com.bank.transfer.client.FraudClient;
import com.bank.transfer.client.NotificationClient;
import com.bank.transfer.domain.AttemptOutcome;
import com.bank.transfer.domain.SagaAttempt;
import com.bank.transfer.persistence.TransferRepository;
import org.springframework.stereotype.Component;

/** Bir saga'yı alıp gidebildiği yere kadar yürütür. Uzak çağrılar transaction dışındadır. */
@Component
class SagaWorker {

  private final SagaProgress progress;
  private final TransferRepository transfers;
  private final FraudClient fraud;
  private final AccountClient account;
  private final FastGatewayClient fast;
  private final NotificationClient notification;

  SagaWorker(
      SagaProgress progress,
      TransferRepository transfers,
      FraudClient fraud,
      AccountClient account,
      FastGatewayClient fast,
      NotificationClient notification) {
    this.progress = progress;
    this.transfers = transfers;
    this.fraud = fraud;
    this.account = account;
    this.fast = fast;
    this.notification = notification;
  }

  /**
   * @return iş bulunduysa {@code true}
   */
  boolean runNext() {
    var claimed = progress.claimNext();
    var current = claimed;
    while (current.isPresent()) {
      var attempt = current.get();
      var outcome =
          attempt.interrupted() ? new Unknown("Önceki deneme yarım kaldı") : call(attempt);
      current =
          progress.record(attempt, toRecord(outcome), SagaDecider.decide(attempt.step(), outcome));
    }
    return claimed.isPresent();
  }

  private CallOutcome call(SagaAttempt attempt) {
    var id = attempt.transferId();
    var transfer = transfers.find(id).orElseThrow();
    return switch (attempt.step()) {
      case FRAUD_CHECK -> fraud.check(id, transfer.order());
      case HOLD -> account.hold(id, transfer.order());
      case FAST_SEND -> fast.send(id, transfer.order());
      case CAPTURE -> account.capture(id);
      case NOTIFY -> notification.send(transfer);
      case DONE, MANUAL_REVIEW ->
          throw new IllegalArgumentException("Çağrısı olmayan adım: " + attempt.step());
    };
  }

  private static AttemptOutcome toRecord(CallOutcome outcome) {
    return switch (outcome) {
      case Success() -> AttemptOutcome.SUCCESS;
      case Rejected(var code) -> AttemptOutcome.REJECTED;
      case NotProcessed(var reason) -> AttemptOutcome.NOT_PROCESSED;
      case Unknown(var reason) -> AttemptOutcome.UNKNOWN;
    };
  }
}
