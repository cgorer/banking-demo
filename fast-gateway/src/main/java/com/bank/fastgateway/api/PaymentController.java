package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.PaymentOrder;
import com.bank.fastgateway.service.PaymentService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payments/{transferId}")
class PaymentController {

  private final PaymentService service;

  PaymentController(PaymentService service) {
    this.service = service;
  }

  @PutMapping
  ResponseEntity<?> pay(@PathVariable UUID transferId, @RequestBody PaymentRequest request) {
    var order =
        new PaymentOrder(
            transferId, request.senderIban(), request.receiverIban(), request.amount());
    var decision = service.pay(order);
    return switch (decision) {
      case ACCEPTED -> ResponseEntity.ok(PaymentResponse.of(transferId, decision));
      case RECEIVER_ACCOUNT_CLOSED ->
          Problems.response(HttpStatus.UNPROCESSABLE_CONTENT, "Ödeme reddedildi", decision.name());
    };
  }

  @GetMapping
  ResponseEntity<?> find(@PathVariable UUID transferId) {
    var decision = service.find(transferId);
    if (decision.isEmpty()) {
      return Problems.response(HttpStatus.NOT_FOUND, "Ödeme bulunamadı", "PAYMENT_NOT_FOUND");
    }
    return ResponseEntity.ok(PaymentResponse.of(transferId, decision.get()));
  }
}
