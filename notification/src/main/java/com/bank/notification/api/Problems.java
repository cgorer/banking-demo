package com.bank.notification.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** RFC 9457 hata gövdesi; çağıran taraf yalnızca {@code code} alanına göre karar verir. */
final class Problems {

  private Problems() {}

  static ResponseEntity<Object> response(HttpStatus status, String title, String code) {
    var problem = ProblemDetail.forStatus(status);
    problem.setTitle(title);
    problem.setProperty("code", code);
    return ResponseEntity.of(problem).build();
  }
}
