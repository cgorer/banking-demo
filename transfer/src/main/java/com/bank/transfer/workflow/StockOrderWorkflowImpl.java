package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.util.UUID;

/** Bloke, emir (pivot), capture, sonuç (SPEC-hisse 4.2). Kurallar {@link HoldSaga}'dadır. */
@WorkflowImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
public class StockOrderWorkflowImpl implements StockOrderWorkflow {

  private final StockOrderActivities checks =
      Workflow.newActivityStub(StockOrderActivities.class, RetryPolicies.CHECK);
  private final StockOrderActivities orders =
      Workflow.newActivityStub(StockOrderActivities.class, RetryPolicies.PIVOT);
  private final StockOrderActivities uncertainOrders =
      Workflow.newActivityStub(StockOrderActivities.class, RetryPolicies.PIVOT_RESOLUTION);
  private final StockOrderActivities uncertainOrdersAfterAlert =
      Workflow.newActivityStub(
          StockOrderActivities.class, RetryPolicies.PIVOT_RESOLUTION_AFTER_ALERT);
  private final StockOrderRecordActivities orderRecord =
      Workflow.newActivityStub(StockOrderRecordActivities.class, RetryPolicies.OUTCOME_RECORD);

  private final HoldSaga saga =
      new HoldSaga(
          checks::placeOrderHold,
          new HoldSaga.Pivot(
              "Hisse emri",
              orders::placeOrder,
              uncertainOrders::resolveOrder,
              uncertainOrdersAfterAlert::resolveOrder,
              StockOrderActivities.REJECTIONS,
              FailureCode.STOCK_UNAVAILABLE),
          orderRecord);

  @Override
  public void run(UUID orderId) {
    saga.reviewOnFailure(orderId, () -> saga.recordOutcome(orderId, saga.moveMoney(orderId)));
  }
}
