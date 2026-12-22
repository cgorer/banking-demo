package com.bank.transfer.workflow;

import com.bank.transfer.persistence.TransferRepository;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Kaydedilmiş havalenin workflow'unu başlatır ve başladığını havaleye yazar. */
@Component
public class WorkflowStarter {

  private final WorkflowClient temporal;
  private final TransferRepository transfers;

  WorkflowStarter(WorkflowClient temporal, TransferRepository transfers) {
    this.temporal = temporal;
    this.transfers = transfers;
  }

  public void start(UUID transferId) {
    var workflow =
        temporal.newWorkflowStub(
            TransferWorkflow.class,
            WorkflowOptions.newBuilder()
                .setWorkflowId(TransferWorkflow.idFor(transferId))
                .setTaskQueue(TransferWorkflow.TASK_QUEUE)
                .build());
    WorkflowClient.start(workflow::run, transferId);
    transfers.markWorkflowStarted(transferId);
  }
}
