package com.bank.transfer.api;

import com.bank.transfer.domain.IdempotencyKeyReusedException;
import com.bank.transfer.domain.StockOrderNotFoundException;
import com.bank.transfer.domain.TransferNotFoundException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiAdvice extends ResponseEntityExceptionHandler {

  @InitBinder
  void useStrictUuids(WebDataBinder binder) {
    binder.registerCustomEditor(UUID.class, new StrictUuidEditor());
  }

  @ExceptionHandler
  ResponseEntity<Object> handle(IdempotencyKeyReusedException e) {
    return Problems.response(
        HttpStatus.CONFLICT, "Anahtar farklı içerikle kullanılmış", "IDEMPOTENCY_KEY_REUSED");
  }

  @ExceptionHandler
  ResponseEntity<Object> handle(TransferNotFoundException e) {
    return Problems.response(HttpStatus.NOT_FOUND, "Havale bulunamadı", "TRANSFER_NOT_FOUND");
  }

  @ExceptionHandler
  ResponseEntity<Object> handle(StockOrderNotFoundException e) {
    return Problems.response(
        HttpStatus.NOT_FOUND, "Hisse emri bulunamadı", "STOCK_ORDER_NOT_FOUND");
  }

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (status.isSameCodeAs(HttpStatus.BAD_REQUEST)) {
      return Problems.response(HttpStatus.BAD_REQUEST, "Geçersiz istek", "INVALID_REQUEST");
    }
    return super.handleExceptionInternal(e, body, headers, status, request);
  }
}
