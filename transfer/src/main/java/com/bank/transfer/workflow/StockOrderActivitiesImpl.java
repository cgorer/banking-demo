package com.bank.transfer.workflow;

import com.bank.transfer.client.AccountClient;
import com.bank.transfer.client.StockClient;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.persistence.StockOrderRepository;
import io.temporal.spring.boot.ActivityImpl;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
@ActivityImpl(taskQueues = TransferWorkflow.TASK_QUEUE)
class StockOrderActivitiesImpl implements StockOrderActivities {

  private final StockOrderRepository orders;
  private final AccountClient account;
  private final StockClient stock;

  StockOrderActivitiesImpl(StockOrderRepository orders, AccountClient account, StockClient stock) {
    this.orders = orders;
    this.account = account;
    this.stock = stock;
  }

  @Override
  public StepResult placeOrderHold(UUID orderId) {
    var purchase = get(orderId);
    return StepResult.of(account.hold(orderId, purchase.senderIban(), purchase.amount()));
  }

  @Override
  public StepResult placeOrder(UUID orderId) {
    return StepResult.of(stock.place(orderId, get(orderId)));
  }

  @Override
  public StepResult resolveOrder(UUID orderId) {
    return StepResult.resolved(stock.query(orderId), () -> placeOrder(orderId), REJECTIONS);
  }

  private StockPurchase get(UUID orderId) {
    return orders.find(orderId).orElseThrow().purchase();
  }
}
