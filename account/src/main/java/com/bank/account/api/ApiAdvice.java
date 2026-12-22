package com.bank.account.api;

import com.bank.account.domain.IdempotencyConflictException;
import java.sql.SQLException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiAdvice extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiAdvice.class);

  @InitBinder
  void useStrictUuids(WebDataBinder binder) {
    binder.registerCustomEditor(UUID.class, new StrictUuidEditor());
  }

  @ExceptionHandler
  ResponseEntity<Object> handle(IdempotencyConflictException e) {
    return Problems.response(
        HttpStatus.CONFLICT, "Kimlik farklı içerikle kullanılmış", "IDEMPOTENCY_CONFLICT");
  }

  /**
   * Veritabanı bağlantısı hiç alınamadıysa kayıt bırakılmamıştır; "işlenmedi" garantisi yalnızca bu
   * durumda verilebilir. Diğer veritabanı hataları 500 olur, çağıran sonucu belirsiz sayar.
   */
  @ExceptionHandler
  ResponseEntity<Object> handle(CannotGetJdbcConnectionException e) {
    return temporarilyUnavailable(e);
  }

  /** Transaction içinde bağlantı, ilk sorgudan önce transaction açılırken alınır. */
  @ExceptionHandler
  ResponseEntity<Object> handle(CannotCreateTransactionException e) {
    if (!e.contains(SQLException.class)) {
      throw e;
    }
    return temporarilyUnavailable(e);
  }

  private static ResponseEntity<Object> temporarilyUnavailable(Exception e) {
    log.warn("Veritabanına bağlanılamadı", e);
    return Problems.response(
        HttpStatus.SERVICE_UNAVAILABLE,
        "Servis geçici olarak kullanılamıyor",
        "TEMPORARILY_UNAVAILABLE");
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
