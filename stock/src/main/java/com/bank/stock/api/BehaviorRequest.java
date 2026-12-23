package com.bank.stock.api;

import com.bank.stock.domain.BehaviorMode;

/** {@code times} yoksa davranış süresizdir. */
record BehaviorRequest(BehaviorMode mode, Integer times) {

  BehaviorRequest {
    if (mode == null) {
      throw new IllegalArgumentException("mode zorunludur");
    }
    if (times != null && times < 1) {
      throw new IllegalArgumentException("times en az 1 olmalı");
    }
  }
}
