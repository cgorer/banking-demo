package com.bank.stock.api;

import com.bank.stock.domain.Symbol;
import com.bank.stock.persistence.BehaviorRepository;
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

  @PutMapping("/simulator/behaviors/{symbol}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void setBehavior(@PathVariable Symbol symbol, @RequestBody BehaviorRequest request) {
    behaviors.save(symbol, request.mode(), request.times());
  }
}
