package com.bank.transfer.api;

import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.service.TransferService;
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
class TransferController {

  private final TransferService service;

  TransferController(TransferService service) {
    this.service = service;
  }

  /** Sonucu beklemez; havale kaydedilince döner. */
  @PostMapping("/transfers")
  @ResponseStatus(HttpStatus.ACCEPTED)
  TransferResponse create(
      @RequestHeader("Idempotency-Key") IdempotencyKey key, @RequestBody TransferOrder order) {
    return TransferResponse.from(service.create(key, order));
  }

  @GetMapping("/transfers/{transferId}")
  TransferResponse get(@PathVariable UUID transferId) {
    return TransferResponse.from(service.get(transferId));
  }
}
