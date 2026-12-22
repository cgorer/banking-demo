package com.bank.transfer.workflow;

import com.bank.transfer.persistence.TransferRepository;
import io.grpc.Context;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowException;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowOptions;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Kaydedilmiş havalenin workflow'unu başlatır ve başladığını havaleye yazar (SPEC-temporal 3.2).
 * Aynı havale için birden çok kez, birden çok örnekten çağrılabilir; workflow bir kez çalışır.
 */
@Component
public class WorkflowStarter {

  private static final Logger log = LoggerFactory.getLogger(WorkflowStarter.class);

  // Temporal istemcisi tek başına bir dakika dener; POST ise 5 sn içinde cevaplanmalıdır (AC-39).
  private static final int START_TIMEOUT_SECONDS = 2;

  private final WorkflowClient temporal;
  private final TransferRepository transfers;
  private final ScheduledExecutorService deadlines =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());

  WorkflowStarter(WorkflowClient temporal, TransferRepository transfers) {
    this.temporal = temporal;
    this.transfers = transfers;
  }

  /**
   * Temporal'a ulaşılamazsa istisna fırlatmaz; havaleyi {@link #startUnstarted()} sonra başlatır.
   *
   * @return workflow'un başladığı biliniyorsa {@code true}
   */
  public boolean start(UUID transferId) {
    try {
      startWorkflow(transferId);
    } catch (WorkflowExecutionAlreadyStarted e) {
      log.info("Workflow zaten başlamış transferId={}", transferId);
    } catch (WorkflowException e) {
      log.warn(
          "Workflow başlatılamadı, yeniden denenecek transferId={} neden={}",
          transferId,
          String.valueOf(e.getCause()));
      return false;
    }
    transfers.markWorkflowStarted(transferId);
    return true;
  }

  /** Temporal kapalıyken alınan ya da başlatılamadan uygulamanın öldüğü havaleler. */
  @Scheduled(fixedDelay = 2, timeUnit = TimeUnit.SECONDS)
  void startUnstarted() {
    for (var transferId : transfers.findUnstarted()) {
      if (!start(transferId)) {
        return; // Temporal'a ulaşılamıyor; kalanlar da beklemesin.
      }
    }
  }

  private void startWorkflow(UUID transferId) {
    var workflow =
        temporal.newWorkflowStub(
            TransferWorkflow.class,
            WorkflowOptions.newBuilder()
                .setWorkflowId(TransferWorkflow.idFor(transferId))
                .setTaskQueue(TransferWorkflow.TASK_QUEUE)
                // Varsayılan ayar, bitmiş havaleyi baştan çalıştırırdı.
                .setWorkflowIdReusePolicy(
                    WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .build());
    try (var limited =
        Context.current().withDeadlineAfter(START_TIMEOUT_SECONDS, TimeUnit.SECONDS, deadlines)) {
      limited.run(() -> WorkflowClient.start(workflow::run, transferId));
    }
  }
}
