package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.BehaviorMode;

record BehaviorRequest(BehaviorMode mode, Integer times) {

  BehaviorRequest {
    if (mode == null) {
      throw new IllegalArgumentException("mode zorunludur");
    }
    // Yok saymak, süreli istenen davranışı sessizce süresiz yapardı.
    if (times != null) {
      throw new IllegalArgumentException("times henüz desteklenmiyor");
    }
  }
}
