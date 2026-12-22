package com.bank.transfer.service;

import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.IdempotencyKeyReusedException;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferNotFoundException;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.persistence.TransferRepository;
import com.bank.transfer.workflow.WorkflowStarter;
import io.grpc.StatusRuntimeException;
import io.temporal.client.WorkflowException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TransferService {

  private static final Logger log = LoggerFactory.getLogger(TransferService.class);

  private final TransferRepository transfers;
  private final WorkflowStarter workflows;

  TransferService(TransferRepository transfers, WorkflowStarter workflows) {
    this.transfers = transfers;
    this.workflows = workflows;
  }

  /**
   * Yeni anahtarda havaleyi yazıp başlatır; bilinen anahtarda ilk havaleyi güncel haliyle döner.
   */
  public Transfer create(IdempotencyKey key, TransferOrder order) {
    var id = UUID.randomUUID();
    if (transfers.saveIfKeyIsNew(key, id, order)) {
      log.info("Havale alındı transferId={}", id);
      start(id);
    }
    var transfer = transfers.getByKey(key);
    if (!transfer.order().equals(order)) {
      throw new IdempotencyKeyReusedException();
    }
    return transfer;
  }

  /** Havale kaydedildi; başlatılamaması müşteriye hata olarak dönmez. */
  private void start(UUID transferId) {
    try {
      workflows.start(transferId);
    } catch (WorkflowException | StatusRuntimeException e) {
      log.error("Havalenin workflow'u başlatılamadı transferId={}", transferId, e);
    }
  }

  public Transfer get(UUID transferId) {
    return transfers.find(transferId).orElseThrow(() -> new TransferNotFoundException(transferId));
  }
}
