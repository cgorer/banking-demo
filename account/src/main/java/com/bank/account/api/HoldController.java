package com.bank.account.api;

import com.bank.account.service.HoldService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HoldController {

  private final HoldService service;

  HoldController(HoldService service) {
    this.service = service;
  }

  @PutMapping("/holds/{transferId}")
  ResponseEntity<?> place(@PathVariable UUID transferId, @RequestBody HoldRequest request) {
    var hold = service.place(transferId, request.iban(), request.amount());
    return switch (hold.state()) {
      case HELD, CAPTURED -> ResponseEntity.ok(new HoldResponse(transferId, hold.state()));
      case REJECTED ->
          Problems.response(
              HttpStatus.UNPROCESSABLE_CONTENT, "Bloke reddedildi", hold.rejection().name());
      case RELEASED ->
          Problems.response(HttpStatus.CONFLICT, "Bloke konamadı", "HOLD_ALREADY_RELEASED");
    };
  }
}
