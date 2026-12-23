package com.bank.transfer.service;

import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.IdempotencyKeyReusedException;
import com.bank.transfer.domain.StockOrder;
import com.bank.transfer.domain.StockOrderNotFoundException;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.persistence.StockOrderRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class StockOrderService {

  private static final Logger log = LoggerFactory.getLogger(StockOrderService.class);

  private final StockOrderRepository orders;

  StockOrderService(StockOrderRepository orders) {
    this.orders = orders;
  }

  /** Yeni anahtarda emri yazar; bilinen anahtarda ilk emri güncel haliyle döner. */
  public StockOrder create(IdempotencyKey key, StockPurchase purchase) {
    var id = UUID.randomUUID();
    if (orders.saveIfKeyIsNew(key, id, purchase)) {
      log.info("Hisse emri alındı orderId={}", id);
    }

    var order = orders.getByKey(key);
    if (!order.purchase().equals(purchase)) {
      throw new IdempotencyKeyReusedException();
    }
    return order;
  }

  public StockOrder get(UUID orderId) {
    return orders.find(orderId).orElseThrow(() -> new StockOrderNotFoundException(orderId));
  }
}
