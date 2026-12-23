package com.bank.fastgateway.grpc;

import com.bank.fastgateway.domain.StrictUuid;
import io.grpc.ForwardingServerCallListener.SimpleForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

/**
 * Çağrı sürerken yazılan her log satırına havalenin kimliğini ekler (SPEC 19.3.5). Yalnızca log
 * içindir: kimlik gelmese de çağrının sonucu değişmez.
 *
 * <p>En dışta durur; hataları {@link GrpcErrorAdvice}'a ileten interceptor'ın dışında kalmazsa hata
 * satırları kimliksiz yazılır.
 */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE)
class TransferIdLogInterceptor implements ServerInterceptor {

  static final Metadata.Key<String> HEADER =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);
  static final String MDC_KEY = "transferId";

  @Override
  public <Q, R> ServerCall.Listener<Q> interceptCall(
      ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
    var transferId = readable(headers.get(HEADER));
    if (transferId == null) {
      return next.startCall(call, headers);
    }
    ServerCall.Listener<Q> listener;
    try (var ignored = MDC.putCloseable(MDC_KEY, transferId)) {
      listener = next.startCall(call, headers);
    }
    return new LoggingListener<>(listener, transferId);
  }

  /** Dışarıdan gelen metin olduğu gibi loga yazılmaz. */
  private static String readable(String header) {
    if (header == null) {
      return null;
    }
    try {
      return StrictUuid.parse(header).toString();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * gRPC bir çağrının olaylarını farklı thread'lerde çalıştırabilir ve thread'leri başka çağrılarda
   * yeniden kullanır; kimlik bu yüzden her olayda ayrı konur ve hemen kaldırılır.
   */
  private static final class LoggingListener<Q> extends SimpleForwardingServerCallListener<Q> {

    private final String transferId;

    LoggingListener(ServerCall.Listener<Q> listener, String transferId) {
      super(listener);
      this.transferId = transferId;
    }

    @Override
    public void onMessage(Q message) {
      logged(() -> super.onMessage(message));
    }

    @Override
    public void onHalfClose() {
      logged(super::onHalfClose);
    }

    @Override
    public void onCancel() {
      logged(super::onCancel);
    }

    @Override
    public void onComplete() {
      logged(super::onComplete);
    }

    @Override
    public void onReady() {
      logged(super::onReady);
    }

    private void logged(Runnable event) {
      try (var ignored = MDC.putCloseable(MDC_KEY, transferId)) {
        event.run();
      }
    }
  }
}
