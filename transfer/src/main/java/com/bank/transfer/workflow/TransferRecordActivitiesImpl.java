package com.bank.transfer.workflow;

import com.bank.transfer.persistence.TransferRepository;
import io.temporal.spring.boot.ActivityImpl;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
@ActivityImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
class TransferRecordActivitiesImpl implements TransferRecordActivities {

  private static final Logger log = LoggerFactory.getLogger(TransferRecordActivitiesImpl.class);

  private final TransferRepository transfers;

  TransferRecordActivitiesImpl(TransferRepository transfers) {
    this.transfers = transfers;
  }

  @Override
  public void complete(UUID transferId) {
    transfers.complete(transferId);
    log.info("Havale tamamlandı transferId={}", transferId);
  }

  @Override
  public void markNotified(UUID transferId) {
    transfers.markNotified(transferId);
  }

  @Override
  public void requireAttention(UUID transferId) {
    transfers.requireAttention(transferId);
    log.error("Havale incelenmeli, nedeni Temporal geçmişinde transferId={}", transferId);
  }
}
