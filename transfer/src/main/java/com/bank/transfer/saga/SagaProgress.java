package com.bank.transfer.saga;

import com.bank.transfer.domain.AttemptOutcome;
import com.bank.transfer.domain.SagaAttempt;
import com.bank.transfer.persistence.SagaRepository;
import com.bank.transfer.persistence.SagaRepository.ClaimedSaga;
import com.bank.transfer.persistence.TransferRepository;
import com.bank.transfer.saga.SagaDecision.Complete;
import com.bank.transfer.saga.SagaDecision.Finish;
import com.bank.transfer.saga.SagaDecision.ManualReview;
import com.bank.transfer.saga.SagaDecision.MoveTo;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Saga'nın kaydını ilerletir. Her metot tek transaction'dır ve uzak çağrı yapmaz (SPEC 6.1). */
@Service
class SagaProgress {

  private static final Logger log = LoggerFactory.getLogger(SagaProgress.class);

  private final SagaRepository sagas;
  private final TransferRepository transfers;
  private final SagaProperties properties;

  SagaProgress(SagaRepository sagas, TransferRepository transfers, SagaProperties properties) {
    this.sagas = sagas;
    this.transfers = transfers;
    this.properties = properties;
  }

  /** Zamanı gelen bir saga'yı alır ve denemesini yazar; iş yoksa boş döner. */
  @Transactional
  public Optional<SagaAttempt> claimNext() {
    return sagas
        .claimNext(properties.lease())
        .map(saga -> sagas.findInterrupted(saga).orElseGet(() -> sagas.startAttempt(saga)));
  }

  /**
   * Denemenin sonucunu ve kararı yazar.
   *
   * @return aynı saga'nın sıradaki denemesi; saga durduysa, bittiyse ya da başka işçiye geçtiyse
   *     boş
   */
  @Transactional
  public Optional<SagaAttempt> record(
      SagaAttempt attempt, AttemptOutcome outcome, SagaDecision decision) {
    var transferId = attempt.transferId();
    if (!sagas.moveTo(decision.nextStep(), attempt, properties.lease())) {
      log.warn(
          "Geç kalan sonuç yazılmadı, saga başka işçide transferId={} step={}",
          transferId,
          attempt.step());
      return Optional.empty();
    }
    sagas.finishAttempt(attempt, outcome);
    switch (decision) {
      case MoveTo(var step) -> {}
      case Complete() -> transfers.complete(transferId);
      case Finish() -> transfers.markNotified(transferId);
      case ManualReview(var reason) ->
          log.error(
              "Havale incelenmeli transferId={} step={} neden={}",
              transferId,
              attempt.step(),
              reason);
    }
    log.info(
        "Saga ilerledi transferId={} {} -> {}", transferId, attempt.step(), decision.nextStep());
    if (!decision.nextStep().isActive()) {
      return Optional.empty();
    }
    return Optional.of(
        sagas.startAttempt(new ClaimedSaga(transferId, decision.nextStep(), attempt.version())));
  }
}
