package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.Iban;
import com.bank.fastgateway.persistence.BehaviorRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Yalnızca testler ve demo içindir; {@code transfer} bu adresi çağırmaz. */
@RestController
class BehaviorController {

  private final BehaviorRepository behaviors;

  BehaviorController(BehaviorRepository behaviors) {
    this.behaviors = behaviors;
  }

  @PutMapping("/simulator/behaviors/{receiverIban}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void setBehavior(@PathVariable Iban receiverIban, @RequestBody BehaviorRequest request) {
    behaviors.save(receiverIban, request.mode(), request.times());
  }
}
