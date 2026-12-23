package com.bank.transfer.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.UUID;

/**
 * Bir hisse emrinin baştan sona yürütülmesi; {@link TransferWorkflow} ile aynı kuyrukta çalışır.
 */
@WorkflowInterface
public interface StockOrderWorkflow {

  /** Emrin içeriği girdide taşınmaz; Temporal geçmişinde müşteri bilgisi bulunmamalıdır. */
  @WorkflowMethod
  void run(UUID orderId);

  static String idFor(UUID orderId) {
    return "stock-order-" + orderId;
  }
}
