package com.bank.transfer.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.UUID;

/** Bir havalenin baştan sona yürütülmesi. */
@WorkflowInterface
public interface TransferWorkflow {

  String TASK_QUEUE = "transfer";

  /** Havalenin içeriği girdide taşınmaz; Temporal geçmişinde müşteri bilgisi bulunmamalıdır. */
  @WorkflowMethod
  void run(UUID transferId);

  static String idFor(UUID transferId) {
    return "transfer-" + transferId;
  }
}
