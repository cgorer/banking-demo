package com.bank.fraud.service;

import com.bank.fraud.domain.Amount;
import com.bank.fraud.domain.FraudCheck;
import com.bank.fraud.domain.FraudDecision;
import com.bank.fraud.domain.Iban;
import com.bank.fraud.domain.IdempotencyConflictException;
import com.bank.fraud.persistence.FraudCheckRepository;
import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class FraudCheckService {

  private static final Logger log = LoggerFactory.getLogger(FraudCheckService.class);
  private static final BigDecimal LIMIT = new BigDecimal("50000.00");

  private final FraudCheckRepository repository;

  FraudCheckService(FraudCheckRepository repository) {
    this.repository = repository;
  }

  /** İlk çağrıda karar verir ve saklar; sonraki çağrılarda saklanan kararı döner. */
  public FraudDecision check(UUID transferId, Iban receiverIban, Amount amount) {
    var check = new FraudCheck(transferId, receiverIban, amount, decide(receiverIban, amount));
    if (repository.saveIfAbsent(check)) {
      log.info("Fraud kararı transferId={} decision={}", transferId, check.decision());
      return check.decision();
    }

    var stored = repository.get(transferId);
    if (!stored.isFor(receiverIban, amount)) {
      throw new IdempotencyConflictException(transferId);
    }
    return stored.decision();
  }

  private FraudDecision decide(Iban receiverIban, Amount amount) {
    if (amount.value().compareTo(LIMIT) > 0) {
      return FraudDecision.FRAUD_LIMIT_EXCEEDED;
    }
    if (repository.isBlacklisted(receiverIban)) {
      return FraudDecision.FRAUD_BLACKLISTED;
    }
    return FraudDecision.APPROVED;
  }
}
