package com.bank.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.transfer.InfrastructureTestConfiguration;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.TransferOrder;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.support.ScheduledTaskObservationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** İzler (SPEC 22.3.9). Tempo'nun adresi cevap vermez: izin gidememesi çağrıyı etkilememelidir. */
@AutoConfigureTracing
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:1/v1/traces",
      "management.opentelemetry.tracing.export.schedule-delay=100ms",
      "management.tracing.sampling.probability=1.0",
      "transfer.worker-enabled=false"
    })
@Import({InfrastructureTestConfiguration.class, TracingIT.Spans.class})
class TracingIT {

  private static final String IBAN = "TR540006400000000000002001";
  private static final String SENDER = "TR060006200000000000001001";
  private static final String AMOUNT = "123.45";

  private static final FakeGrpcServer SERVER =
      new FakeGrpcServer(() ->
          ServerInterceptors.intercept(
              new FraudServiceGrpc.FraudServiceImplBase() {}, new TraceRecorder()));

  private static volatile String receivedTrace;

  @LocalServerPort int port;
  @Autowired FraudClient fraud;
  @Autowired InMemorySpanExporter spans;
  @Autowired ObservationRegistry observations;
  @Autowired JdbcClient jdbc;

  private final String traceId = UUID.randomUUID().toString().replace("-", "");

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.fraud.target", SERVER::target);
  }

  @AfterAll
  static void stop() {
    SERVER.close();
  }

  @BeforeEach
  void forgetOldSpans() {
    spans.reset();
  }

  @Test
  void requestContinuesTheCallersTraceDownToTheSql() throws Exception {
    var body =
        "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"%s\"}"
            .formatted(SENDER, IBAN, AMOUNT);
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transfers"))
            .header("traceparent", parent())
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body))
            .build();
    try (var http = HttpClient.newHttpClient()) {
      assertThat(http.send(request, BodyHandlers.discarding()).statusCode()).isEqualTo(202);
    }

    var trace = traceWithSql();
    var server = trace.stream().filter(s -> s.getKind() == SpanKind.SERVER).toList();
    assertThat(server).singleElement().extracting(SpanData::getParentSpanId).isEqualTo(PARENT_SPAN);
    assertThat(trace.toString())
        .contains("db.system.name=\"postgresql\"", "peer.service=\"transfer-db\"", "INSERT")
        .doesNotContain(IBAN, AMOUNT);
  }

  @Test
  void callToAParticipantCarriesTheTrace() {
    var order = new TransferOrder(new Iban(SENDER), new Iban(IBAN), Amount.parse(AMOUNT));

    Observation.createNotStarted("test", observations)
        .observe(() -> fraud.check(UUID.randomUUID(), order));

    var call =
        await()
            .until(
                () -> finished().stream().filter(s -> s.getKind() == SpanKind.CLIENT).findFirst(),
                Optional::isPresent)
            .orElseThrow();
    assertThat(call.getName()).isEqualTo("bank.fraud.v1.FraudService/CheckTransfer");
    assertThat(receivedTrace).startsWith("00-" + call.getTraceId() + "-" + call.getSpanId() + "-");
    assertThat(finished().toString()).doesNotContain(SENDER, IBAN, AMOUNT);
  }

  /** PostgreSQL, reddettiği satırın bütün değerlerini hata metnine ekler. */
  @Test
  void databaseErrorDoesNotLeakTheRow() {
    Observation.createNotStarted("test", observations)
        .observe(() ->
            assertThatThrownBy(() ->
                    jdbc.sql(
                            """
                            INSERT INTO transfer (id, idempotency_key, sender_iban, receiver_iban, amount,
                                                  status, notification_status)
                            VALUES (?, 'x', ?, ?, ?, 'PENDING', 'NONE')
                            """)
                        .params(UUID.randomUUID(), IBAN, SENDER, -987.65)
                        .update())
                .isNotNull());

    await().until(() -> finished().stream().anyMatch(s -> !s.getEvents().isEmpty()));
    assertThat(finished().toString()).contains("transfer").doesNotContain(IBAN, "987.65");
  }

  /** Kubernetes sağlık adresini, WorkflowStarter de tabloları sürekli sorar; izler dolmamalıdır. */
  @Test
  void healthChecksAndBackgroundTasksAreNotTraced() throws Exception {
    var health =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"));
    try (var http = HttpClient.newHttpClient()) {
      http.send(health.build(), BodyHandlers.discarding());
    }

    Thread.sleep(2500);
    assertThat(finished()).isEmpty();
  }

  /** Elenen iş yine de "şu anki gözlem" olur; içindeki SQL kendi başına iz açmamalıdır. */
  @Test
  void sqlOfAnUntracedTaskIsNotTraced() {
    Observation.createNotStarted("task", TracingIT::backgroundTask, observations)
        .observe(() -> jdbc.sql("SELECT count(*) FROM transfer").query(Long.class).single());

    Observation.createNotStarted("test", observations)
        .observe(() -> jdbc.sql("SELECT count(*) FROM stock_order").query(Long.class).single());
    await().until(() -> finished().stream().anyMatch(s -> s.getName().contains("stock_order")));
    assertThat(finished()).noneMatch(s -> s.getName().contains("SELECT transfer"));
  }

  private static final String PARENT_SPAN = "00f067aa0ba902b7";

  private String parent() {
    return "00-" + traceId + "-" + PARENT_SPAN + "-01";
  }

  /** Çağıranın izindeki span'ler; SQL'inki geldiğinde tamamdır, sunucununki en son kapanır. */
  private List<SpanData> traceWithSql() {
    return await()
        .until(
            () -> finished().stream().filter(s -> s.getTraceId().equals(traceId)).toList(),
            found ->
                found.stream().anyMatch(s -> s.getKind() == SpanKind.CLIENT)
                    && found.stream().anyMatch(s -> s.getKind() == SpanKind.SERVER));
  }

  private List<SpanData> finished() {
    return spans.getFinishedSpanItems();
  }

  private static ScheduledTaskObservationContext backgroundTask() {
    try {
      return new ScheduledTaskObservationContext("", Object.class.getMethod("toString"));
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final class TraceRecorder implements ServerInterceptor {
    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(
        ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
      receivedTrace = headers.get(Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER));
      return next.startCall(call, headers);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Spans {
    @Bean
    InMemorySpanExporter spanRecorder() {
      return InMemorySpanExporter.create();
    }
  }
}
