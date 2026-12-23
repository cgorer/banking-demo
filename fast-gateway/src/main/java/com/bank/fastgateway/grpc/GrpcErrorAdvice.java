package com.bank.fastgateway.grpc;

import com.bank.fastgateway.domain.IdempotencyConflictException;
import com.bank.fastgateway.domain.SimulatedOutageException;
import io.grpc.Status;
import io.grpc.StatusException;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.advice.GrpcAdvice;
import org.springframework.grpc.server.advice.GrpcExceptionHandler;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * SPEC 19.3.2 tablosu.
 *
 * <p>Sınıf ve metotlar {@code public} olmalıdır: Spring gRPC, Spring MVC'nin aksine erişemediği
 * metodu çağırmaz ve her hatayı {@code INTERNAL} yapar.
 */
@GrpcAdvice
public class GrpcErrorAdvice {

  private static final Logger log = LoggerFactory.getLogger(GrpcErrorAdvice.class);

  @GrpcExceptionHandler
  public StatusException handle(InvalidRequestException e) {
    return GrpcErrors.error(Status.Code.INVALID_ARGUMENT, "Geçersiz istek", "INVALID_REQUEST");
  }

  @GrpcExceptionHandler
  public StatusException handle(IdempotencyConflictException e) {
    return GrpcErrors.error(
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
    return databaseUnreachable(e);
  }

  /** Transaction içinde bağlantı, ilk sorgudan önce transaction açılırken alınır. */
  @GrpcExceptionHandler
  public StatusException handle(CannotCreateTransactionException e) {
    return e.contains(SQLException.class) ? databaseUnreachable(e) : unexpected(e);
  }

  @GrpcExceptionHandler
  public StatusException handle(Exception e) {
    return unexpected(e);
  }

  @GrpcExceptionHandler
  public StatusException handle(SimulatedOutageException e) {
    return temporarilyUnavailable();
  }

  private static StatusException databaseUnreachable(Exception e) {
    log.warn("Veritabanına bağlanılamadı", e);
    return temporarilyUnavailable();
  }

  private static StatusException temporarilyUnavailable() {
    return GrpcErrors.error(
        Status.Code.UNAVAILABLE, "Servis geçici olarak kullanılamıyor", "TEMPORARILY_UNAVAILABLE");
  }

  private static StatusException unexpected(Exception e) {
    log.error("Beklenmeyen hata", e);
    return Status.INTERNAL.withDescription("Beklenmeyen hata").asException();
  }
}
