package com.bank.fastgateway.service;

import com.bank.fastgateway.domain.BehaviorMode;
import com.bank.fastgateway.domain.IdempotencyConflictException;
import com.bank.fastgateway.domain.Payment;
import com.bank.fastgateway.domain.PaymentDecision;
import com.bank.fastgateway.domain.PaymentOrder;
import com.bank.fastgateway.domain.SimulatedOutageException;
import com.bank.fastgateway.persistence.BehaviorRepository;
import com.bank.fastgateway.persistence.PaymentRepository;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentRepository payments;
  private final BehaviorRepository behaviors;
  private final TransactionTemplate transactions;

  PaymentService(
      PaymentRepository payments, BehaviorRepository behaviors, TransactionTemplate transactions) {
    this.payments = payments;
    this.behaviors = behaviors;
    this.transactions = transactions;
  }

  /**
   * İlk çağrıda karar verir ve saklar. Saklanan karar, simülatörün o anki modundan önce gelir ve
   * modun sayacını kullanmaz.
   *
   * @return karar; simülatör cevap vermeyecekse boş
   */
  public Optional<PaymentDecision> pay(PaymentOrder order) {
    var stored = payments.find(order.transferId());
    if (stored.isPresent()) {
      return Optional.of(repeat(order, stored.get()));
    }

    var mode = transactions.execute(status -> applyMode(order, status));
    if (mode.isEmpty()) {
      return Optional.of(repeat(order, payments.find(order.transferId()).orElseThrow()));
    }
    log.info("Simülatör davranışı transferId={} mode={}", order.transferId(), mode.get());
    return switch (mode.get()) {
      case ACCEPT -> Optional.of(PaymentDecision.ACCEPTED);
      case REJECT -> Optional.of(PaymentDecision.RECEIVER_ACCOUNT_CLOSED);
      case UNAVAILABLE -> throw new SimulatedOutageException();
      case ACCEPT_NO_RESPONSE, DROP_NO_RESPONSE -> Optional.empty();
    };
  }

  /**
   * Sayacı düşürür ve varsa kararı aynı transaction'da saklar.
   *
   * @return uygulanan mod; eş zamanlı bir çağrı kararı önce sakladıysa boş, sayaç da geri alınır
   */
  private Optional<BehaviorMode> applyMode(PaymentOrder order, TransactionStatus status) {
    var mode = behaviors.use(order.receiverIban());
    var saved =
        switch (mode) {
          case ACCEPT, ACCEPT_NO_RESPONSE ->
              payments.saveIfAbsent(new Payment(order, PaymentDecision.ACCEPTED));
          case REJECT ->
              payments.saveIfAbsent(new Payment(order, PaymentDecision.RECEIVER_ACCOUNT_CLOSED));
          case UNAVAILABLE, DROP_NO_RESPONSE -> true;
        };
    if (!saved) {
      status.setRollbackOnly();
      return Optional.empty();
    }
    return Optional.of(mode);
  }

  public Optional<PaymentDecision> find(UUID transferId) {
    return payments.find(transferId).map(Payment::decision);
  }

  private static PaymentDecision repeat(PaymentOrder order, Payment stored) {
    if (!stored.order().hasSameContentAs(order)) {
      throw new IdempotencyConflictException(order.transferId());
    }
    return stored.decision();
  }
}
