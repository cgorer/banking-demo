package com.bank.fastgateway.service;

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

@Service
public class PaymentService {

  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentRepository payments;
  private final BehaviorRepository behaviors;

  PaymentService(PaymentRepository payments, BehaviorRepository behaviors) {
    this.payments = payments;
    this.behaviors = behaviors;
  }

  /** İlk çağrıda karar verir ve saklar. Saklanan karar, simülatörün o anki modundan önce gelir. */
  public PaymentDecision pay(PaymentOrder order) {
    var stored = payments.find(order.transferId());
    if (stored.isPresent()) {
      return repeat(order, stored.get());
    }

    var payment = new Payment(order, decide(order));
    if (payments.saveIfAbsent(payment)) {
      log.info("Ödeme kararı transferId={} decision={}", order.transferId(), payment.decision());
      return payment.decision();
    }
    // Eş zamanlı bir çağrı önce kaydetti; geçerli olan onun kararı.
    return repeat(order, payments.find(order.transferId()).orElseThrow());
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

  private PaymentDecision decide(PaymentOrder order) {
    return switch (behaviors.modeFor(order.receiverIban())) {
      case ACCEPT -> PaymentDecision.ACCEPTED;
      case REJECT -> PaymentDecision.RECEIVER_ACCOUNT_CLOSED;
      case UNAVAILABLE -> throw new SimulatedOutageException();
    };
  }
}
