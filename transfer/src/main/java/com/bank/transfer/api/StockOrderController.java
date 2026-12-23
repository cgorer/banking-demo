package com.bank.transfer.api;

import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.service.StockOrderService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StockOrderController {

  private final StockOrderService service;

  StockOrderController(StockOrderService service) {
    this.service = service;
  }

  /** Sonucu beklemez; emir kaydedilince döner. */
  @PostMapping("/stock-orders")
  @ResponseStatus(HttpStatus.ACCEPTED)
  StockOrderResponse create(
      @RequestHeader("Idempotency-Key") IdempotencyKey key, @RequestBody StockPurchase purchase) {
    return StockOrderResponse.from(service.create(key, purchase));
  }

  @GetMapping("/stock-orders/{orderId}")
  StockOrderResponse get(@PathVariable UUID orderId) {
    return StockOrderResponse.from(service.get(orderId));
  }
}
