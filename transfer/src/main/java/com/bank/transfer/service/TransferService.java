package com.bank.transfer.service;

import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.IdempotencyKeyReusedException;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferNotFoundException;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.persistence.SagaRepository;
import com.bank.transfer.persistence.TransferRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferService {

  private static final Logger log = LoggerFactory.getLogger(TransferService.class);

  private final TransferRepository transfers;
  private final SagaRepository sagas;

  TransferService(TransferRepository transfers, SagaRepository sagas) {
    this.transfers = transfers;
    this.sagas = sagas;
  }

  /**
   * Yeni anahtarda havaleyi ve saga'sını birlikte yazar; bilinen anahtarda ilk havaleyi güncel
   * haliyle döner.
   */
  @Transactional
  public Transfer create(IdempotencyKey key, TransferOrder order) {
    var id = UUID.randomUUID();
    if (transfers.saveIfKeyIsNew(key, id, order)) {
      sagas.start(id);
      log.info("Havale alındı transferId={}", id);
    }

    var transfer = transfers.getByKey(key);
    if (!transfer.order().equals(order)) {
      throw new IdempotencyKeyReusedException();
    }
    return transfer;
  }

  public Transfer get(UUID transferId) {
    return transfers.find(transferId).orElseThrow(() -> new TransferNotFoundException(transferId));
  }
}
