package com.bank.stock.service;

import com.bank.stock.domain.BehaviorMode;
import com.bank.stock.domain.DecidedOrder;
import com.bank.stock.domain.IdempotencyConflictException;
import com.bank.stock.domain.Order;
import com.bank.stock.domain.OrderDecision;
import com.bank.stock.domain.SimulatedOutageException;
import com.bank.stock.persistence.BehaviorRepository;
import com.bank.stock.persistence.OrderRepository;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

  private static final Logger log = LoggerFactory.getLogger(OrderService.class);

  private final OrderRepository orders;
  private final BehaviorRepository behaviors;
  private final TransactionTemplate transactions;

  OrderService(
      OrderRepository orders, BehaviorRepository behaviors, TransactionTemplate transactions) {
    this.orders = orders;
    this.behaviors = behaviors;
    this.transactions = transactions;
  }

  /**
   * İlk çağrıda karar verir ve saklar. Saklanan karar, simülatörün o anki modundan önce gelir ve
   * modun sayacını kullanmaz.
   *
   * @return karar; simülatör cevap vermeyecekse boş
   */
  public Optional<OrderDecision> place(Order order) {
    var stored = orders.find(order.orderId());
    if (stored.isPresent()) {
      return Optional.of(repeat(order, stored.get()));
    }

    var mode = transactions.execute(status -> applyMode(order, status));
    if (mode.isEmpty()) {
      return Optional.of(repeat(order, orders.find(order.orderId()).orElseThrow()));
    }
    log.info("Simülatör davranışı orderId={} mode={}", order.orderId(), mode.get());
    return switch (mode.get()) {
      case ACCEPT -> Optional.of(OrderDecision.EXECUTED);
      case REJECT -> Optional.of(OrderDecision.REJECTED);
      case UNAVAILABLE -> throw new SimulatedOutageException();
      case ACCEPT_NO_RESPONSE, DROP_NO_RESPONSE -> Optional.empty();
    };
  }

  /**
   * Sayacı düşürür ve varsa kararı aynı transaction'da saklar.
   *
   * @return uygulanan mod; eş zamanlı bir çağrı kararı önce sakladıysa boş, sayaç da geri alınır
   */
  private Optional<BehaviorMode> applyMode(Order order, TransactionStatus status) {
    var mode = behaviors.use(order.symbol());
    var saved =
        switch (mode) {
          case ACCEPT, ACCEPT_NO_RESPONSE ->
              orders.saveIfAbsent(new DecidedOrder(order, OrderDecision.EXECUTED));
          case REJECT -> orders.saveIfAbsent(new DecidedOrder(order, OrderDecision.REJECTED));
          case UNAVAILABLE, DROP_NO_RESPONSE -> true;
        };
    if (!saved) {
      status.setRollbackOnly();
      return Optional.empty();
    }
    return Optional.of(mode);
  }

  public Optional<OrderDecision> find(UUID orderId) {
    return orders.find(orderId).map(DecidedOrder::decision);
  }

  private static OrderDecision repeat(Order order, DecidedOrder stored) {
    if (!stored.order().hasSameContentAs(order)) {
      throw new IdempotencyConflictException(order.orderId());
    }
    return stored.decision();
  }
}
