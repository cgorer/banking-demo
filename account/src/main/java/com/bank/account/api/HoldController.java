package com.bank.account.api;

import com.bank.account.domain.HoldState;
import com.bank.account.service.HoldService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

  @PostMapping("/holds/{transferId}/capture")
  ResponseEntity<?> capture(@PathVariable UUID transferId) {
    var hold = service.capture(transferId);
    if (hold.isEmpty()) {
      return Problems.response(HttpStatus.NOT_FOUND, "Bloke bulunamadı", "HOLD_NOT_FOUND");
    }
    return switch (hold.get().state()) {
      case CAPTURED -> ResponseEntity.ok(new HoldResponse(transferId, HoldState.CAPTURED));
      case RELEASED -> captureConflict("HOLD_ALREADY_RELEASED");
      case REJECTED -> captureConflict("HOLD_REJECTED");
      case HELD -> throw new IllegalStateException("Capture sonrası bloke HELD kaldı");
    };
  }

  @PostMapping("/holds/{transferId}/release")
  ResponseEntity<?> release(@PathVariable UUID transferId) {
    var hold = service.release(transferId);
    return switch (hold.state()) {
      case RELEASED, REJECTED -> ResponseEntity.ok(new HoldResponse(transferId, hold.state()));
      case CAPTURED ->
          Problems.response(
              HttpStatus.CONFLICT, "Bloke serbest bırakılamaz", "HOLD_ALREADY_CAPTURED");
      case HELD -> throw new IllegalStateException("Release sonrası bloke HELD kaldı");
    };
  }

  private static ResponseEntity<?> captureConflict(String code) {
    return Problems.response(HttpStatus.CONFLICT, "Bloke kesinleştirilemez", code);
  }
}
