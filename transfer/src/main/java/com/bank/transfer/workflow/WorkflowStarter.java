package com.bank.transfer.workflow;

import com.bank.transfer.persistence.StockOrderRepository;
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
 * Kaydedilmiş havalenin ya da hisse emrinin workflow'unu başlatır ve başladığını kaydına yazar
 * (SPEC-temporal 3.2). Aynı işlem için birden çok kez, birden çok örnekten çağrılabilir; workflow
 * bir kez çalışır.
 */
@Component
public class WorkflowStarter {

  private static final Logger log = LoggerFactory.getLogger(WorkflowStarter.class);

  // Temporal istemcisi tek başına bir dakika dener; POST ise 5 sn içinde cevaplanmalıdır (AC-39).
  private static final int START_TIMEOUT_SECONDS = 2;

  private final WorkflowClient temporal;
  private final TransferRepository transfers;
  private final StockOrderRepository orders;
  private final ScheduledExecutorService deadlines =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());

  WorkflowStarter(
      WorkflowClient temporal, TransferRepository transfers, StockOrderRepository orders) {
    this.temporal = temporal;
    this.transfers = transfers;
    this.orders = orders;
  }

  /**
   * Temporal'a ulaşılamazsa istisna fırlatmaz; havaleyi {@link #startUnstarted()} sonra başlatır.
   *
   * @return workflow'un başladığı biliniyorsa {@code true}
   */
  public boolean startTransfer(UUID transferId) {
    var workflow =
        temporal.newWorkflowStub(
            TransferWorkflow.class, options(TransferWorkflow.idFor(transferId)));
    var started =
        start(
            TransferWorkflow.idFor(transferId),
            () -> WorkflowClient.start(workflow::run, transferId));
    if (started) {
      transfers.markWorkflowStarted(transferId);
    }
    return started;
  }

  /** {@link #startTransfer(UUID)} gibi. */
  public boolean startStockOrder(UUID orderId) {
    var workflow =
        temporal.newWorkflowStub(
            StockOrderWorkflow.class, options(StockOrderWorkflow.idFor(orderId)));
    var started =
        start(
            StockOrderWorkflow.idFor(orderId), () -> WorkflowClient.start(workflow::run, orderId));
    if (started) {
      orders.markWorkflowStarted(orderId);
    }
    return started;
  }

  /** Temporal kapalıyken alınan ya da başlatılamadan uygulamanın öldüğü işlemler. */
  @Scheduled(fixedDelay = 2, timeUnit = TimeUnit.SECONDS)
  void startUnstarted() {
    // Biri başlatılamazsa Temporal'a ulaşılamıyordur; kalanlar da beklemesin.
    var reachable = transfers.findUnstarted().stream().allMatch(this::startTransfer);
    if (reachable) {
      orders.findUnstarted().stream().allMatch(this::startStockOrder);
    }
  }

  private boolean start(String workflowId, Runnable startWorkflow) {
    try (var limited =
        Context.current().withDeadlineAfter(START_TIMEOUT_SECONDS, TimeUnit.SECONDS, deadlines)) {
      limited.run(startWorkflow);
    } catch (WorkflowExecutionAlreadyStarted e) {
      log.info("Workflow zaten başlamış workflowId={}", workflowId);
    } catch (WorkflowException e) {
      log.warn(
          "Workflow başlatılamadı, yeniden denenecek workflowId={} neden={}",
          workflowId,
          String.valueOf(e.getCause()));
      return false;
    }
    return true;
  }

  private static WorkflowOptions options(String workflowId) {
    return WorkflowOptions.newBuilder()
        .setWorkflowId(workflowId)
        .setTaskQueue(TransferWorkflow.TASK_QUEUE)
        // Varsayılan ayar, bitmiş işlemi baştan çalıştırırdı.
        .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
        .build();
  }
}
