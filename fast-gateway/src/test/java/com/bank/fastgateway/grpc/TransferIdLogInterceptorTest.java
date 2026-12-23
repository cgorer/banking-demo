package com.bank.fastgateway.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

/** Hepsi tek thread'de çalışır; kalan kimlik bir sonraki çağrıya geçerdi. */
class TransferIdLogInterceptorTest {

  private static final List<Consumer<ServerCall.Listener<String>>> EVENTS =
      List.of(
          ServerCall.Listener::onReady,
          listener -> listener.onMessage("istek"),
          ServerCall.Listener::onHalfClose,
          ServerCall.Listener::onComplete,
          ServerCall.Listener::onCancel);

  private final String id = UUID.randomUUID().toString();
  private final List<String> seen = new ArrayList<>();
  private boolean failing;

  @AfterEach
  void clear() {
    MDC.clear();
  }

  @Test
  void everyEventSeesTheIdAndLeavesNothingBehind() {
    var listener = start(id);
    assertThat(MDC.get("transferId")).isNull();

    for (var event : EVENTS) {
      event.accept(listener);
      assertThat(MDC.get("transferId")).isNull();
    }

    assertThat(seen).hasSize(1 + EVENTS.size()).containsOnly(id);
  }

  @Test
  void idIsRemovedEvenWhenTheEventFails() {
    var listener = start(id);
    failing = true;

    for (var event : EVENTS) {
      assertThat(catchThrowable(() -> event.accept(listener))).hasMessage("beklenen");
      assertThat(MDC.get("transferId")).isNull();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "1-1-1-1-1", "sahte satır"})
  void unreadableIdIsIgnored(String header) {
    var listener = start(header);

    EVENTS.forEach(event -> event.accept(listener));

    assertThat(seen).hasSize(1 + EVENTS.size()).containsOnlyNulls();
  }

  @Test
  void missingIdIsIgnored() {
    start(null);

    assertThat(seen).containsOnlyNulls();
  }

  private ServerCall.Listener<String> start(String header) {
    var headers = new Metadata();
    if (header != null) {
      headers.put(TransferIdLogInterceptor.HEADER, header);
    }
    return new TransferIdLogInterceptor()
        .<String, String>interceptCall(
            null,
            headers,
            (call, received) -> {
              record();
              return new RecordingListener();
            });
  }

  private void record() {
    seen.add(MDC.get("transferId"));
    if (failing) {
      throw new IllegalStateException("beklenen");
    }
  }

  private final class RecordingListener extends ServerCall.Listener<String> {
    @Override
    public void onReady() {
      record();
    }

    @Override
    public void onMessage(String message) {
      record();
    }

    @Override
    public void onHalfClose() {
      record();
    }

    @Override
    public void onComplete() {
      record();
    }

    @Override
    public void onCancel() {
      record();
    }
  }
}
