package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.PaymentDecision;
import com.bank.fastgateway.domain.PaymentOrder;
import com.bank.fastgateway.service.PaymentService;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

@RestController
@RequestMapping("/payments/{transferId}")
class PaymentController {

  private final PaymentService service;
  private final Duration noResponseHold;

  PaymentController(
      PaymentService service, @Value("${simulator.no-response-hold}") Duration noResponseHold) {
    this.service = service;
    this.noResponseHold = noResponseHold;
  }

  /**
   * Cevap vermeyen modda istek, thread tutmadan bekletilir. Süre dolunca gövdesiz 504 döner;
   * çağıran bunu kabul ya da ret sayamaz.
   */
  @PutMapping
  DeferredResult<ResponseEntity<?>> pay(
      @PathVariable UUID transferId, @RequestBody PaymentRequest request) {
    var order =
        new PaymentOrder(
            transferId, request.senderIban(), request.receiverIban(), request.amount());
    var response =
        new DeferredResult<ResponseEntity<?>>(
            noResponseHold.toMillis(),
            () -> ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build());
    service.pay(order).ifPresent(decision -> response.setResult(answer(transferId, decision)));
    return response;
  }

  private static ResponseEntity<?> answer(UUID transferId, PaymentDecision decision) {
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
