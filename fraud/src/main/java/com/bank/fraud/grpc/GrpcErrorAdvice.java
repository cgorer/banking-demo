package com.bank.fraud.grpc;

import com.bank.fraud.domain.IdempotencyConflictException;
import com.google.protobuf.Any;
import com.google.rpc.ErrorInfo;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.protobuf.StatusProto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.advice.GrpcAdvice;
import org.springframework.grpc.server.advice.GrpcExceptionHandler;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

/**
 * SPEC 19.3.2 tablosu. Çağıran, {@code ErrorInfo} taşımayan her hatayı belirsiz sayar.
 *
 * <p>Sınıf ve metotlar {@code public} olmalıdır: Spring gRPC, Spring MVC'nin aksine erişemediği
 * metodu çağırmaz ve her hatayı {@code INTERNAL} yapar.
 */
@GrpcAdvice
public class GrpcErrorAdvice {

  private static final Logger log = LoggerFactory.getLogger(GrpcErrorAdvice.class);
  private static final String DOMAIN = "bank.fraud";

  @GrpcExceptionHandler
  public StatusException handle(InvalidRequestException e) {
    return error(Status.Code.INVALID_ARGUMENT, "Geçersiz istek", "INVALID_REQUEST");
  }

  @GrpcExceptionHandler
  public StatusException handle(IdempotencyConflictException e) {
    return error(
        Status.Code.FAILED_PRECONDITION,
        "Kimlik farklı içerikle kullanılmış",
        "IDEMPOTENCY_CONFLICT");
  }

  /**
   * Veritabanı bağlantısı hiç alınamadıysa kayıt bırakılmamıştır; "işlenmedi" garantisi yalnızca bu
   * durumda verilebilir.
   */
  @GrpcExceptionHandler
  public StatusException handle(CannotGetJdbcConnectionException e) {
    log.warn("Veritabanına bağlanılamadı", e);
    return error(
        Status.Code.UNAVAILABLE, "Servis geçici olarak kullanılamıyor", "TEMPORARILY_UNAVAILABLE");
  }

  @GrpcExceptionHandler
  public StatusException handle(Exception e) {
    log.error("Beklenmeyen hata", e);
    return Status.INTERNAL.withDescription("Beklenmeyen hata").asException();
  }

  private static StatusException error(Status.Code code, String message, String reason) {
    var info = ErrorInfo.newBuilder().setDomain(DOMAIN).setReason(reason).build();
    return StatusProto.toStatusException(
        com.google.rpc.Status.newBuilder()
            .setCode(code.value())
            .setMessage(message)
            .addDetails(Any.pack(info))
            .build());
  }
}
