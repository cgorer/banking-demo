package com.bank.account.service;

import com.bank.account.domain.Amount;
import com.bank.account.domain.Hold;
import com.bank.account.domain.HoldRejection;
import com.bank.account.domain.HoldState;
import com.bank.account.domain.Iban;
import com.bank.account.domain.IdempotencyConflictException;
import com.bank.account.persistence.AccountRepository;
import com.bank.account.persistence.HoldRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HoldService {

  private static final Logger log = LoggerFactory.getLogger(HoldService.class);

  private final HoldRepository holds;
  private final AccountRepository accounts;

  HoldService(HoldRepository holds, AccountRepository accounts) {
    this.holds = holds;
    this.accounts = accounts;
  }

  /**
   * İlk çağrıda tutarı bloke eder ya da reddi saklar; sonraki çağrılarda kaydın güncel halini
   * döner. Kilit sırası her zaman önce bloke, sonra hesaptır.
   */
  @Transactional
  public Hold place(UUID transferId, Iban iban, Amount amount) {
    if (holds.insertHeldIfAbsent(transferId, iban, amount)) {
      if (!accounts.hold(iban, amount)) {
        holds.reject(transferId, rejectionFor(iban));
      }
      var hold = holds.get(transferId);
      log.info(
          "Bloke kararı transferId={} state={} rejection={}",
          transferId,
          hold.state(),
          hold.rejection());
      return hold;
    }

    var stored = holds.get(transferId);
    // RELEASED kaydında içerik karşılaştırılmaz: release önce ulaştıysa kayıtta içerik yoktur.
    if (stored.state() != HoldState.RELEASED && !stored.isFor(iban, amount)) {
      throw new IdempotencyConflictException(transferId);
    }
    return stored;
  }

  private HoldRejection rejectionFor(Iban iban) {
    return accounts.find(iban).isPresent()
        ? HoldRejection.INSUFFICIENT_FUNDS
        : HoldRejection.ACCOUNT_NOT_FOUND;
  }
}
