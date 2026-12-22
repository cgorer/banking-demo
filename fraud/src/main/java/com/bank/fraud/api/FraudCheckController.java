package com.bank.fraud.api;

import com.bank.fraud.domain.FraudDecision;
import com.bank.fraud.service.FraudCheckService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FraudCheckController {

  private final FraudCheckService service;

  FraudCheckController(FraudCheckService service) {
    this.service = service;
  }

  @PutMapping("/fraud-checks/{transferId}")
  ResponseEntity<?> check(@PathVariable UUID transferId, @RequestBody FraudCheckRequest request) {
    var decision = service.check(transferId, request.receiverIban(), request.amount());
    return switch (decision) {
      case APPROVED -> ResponseEntity.ok(new FraudApproval(transferId, decision));
      case FRAUD_LIMIT_EXCEEDED, FRAUD_BLACKLISTED -> rejected(decision);
    };
  }

  private static ResponseEntity<?> rejected(FraudDecision decision) {
    return Problems.response(
        HttpStatus.UNPROCESSABLE_CONTENT, "Havale riskli bulundu", decision.name());
  }
}
