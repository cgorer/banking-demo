package com.bank.fraud;

import static com.bank.fraud.FraudGrpcClient.APPROVED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** İzler (SPEC 22.3.9). Tempo'nun adresi cevap vermez: izin gidememesi çağrıyı etkilememelidir. */
@AutoConfigureTracing
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:1/v1/traces",
      "management.opentelemetry.tracing.export.schedule-delay=100ms",
      "management.tracing.sampling.probability=1.0"
    })
@Import({PostgresTestConfiguration.class, TracingIT.Spans.class})
@ExtendWith(OutputCaptureExtension.class)
class TracingIT {

  private static final String IBAN = "TR540006400000000000002001";
  private static final String AMOUNT = "123.45";

  @LocalServerPort int port;
  @LocalGrpcServerPort int grpcPort;
  @Autowired InMemorySpanExporter spans;
  @Autowired ObservationRegistry observations;
  @Autowired JdbcClient jdbc;

  private final String traceId = UUID.randomUUID().toString().replace("-", "");

  @BeforeEach
  void forgetOldSpans() {
    spans.reset();
  }

  @Test
  void grpcCallContinuesTheCallersTraceDownToTheSql() {
    try (var fraud = new FraudGrpcClient(grpcPort)) {
      var id = UUID.randomUUID();
      assertThat(fraud.checkInTrace(parent(), id, IBAN, AMOUNT)).isEqualTo(APPROVED);
    }

    var trace = traceWithSql();
    var server = trace.stream().filter(s -> s.getKind() == SpanKind.SERVER).toList();
    assertThat(server).singleElement().extracting(SpanData::getParentSpanId).isEqualTo(PARENT_SPAN);
    assertThat(trace.toString())
        .contains("db.system.name=\"postgresql\"", "peer.service=\"fraud-db\"", "INSERT")
        .doesNotContain(IBAN, AMOUNT);
  }

  /** PostgreSQL, reddettiği satırın bütün değerlerini hata metnine ekler. */
  @Test
  void databaseErrorDoesNotLeakTheRow() {
    Observation.createNotStarted("test", observations)
        .observe(() ->
            assertThatThrownBy(() ->
                    jdbc.sql("INSERT INTO fraud_check VALUES (?, ?, ?, 'APPROVED')")
                        .params(UUID.randomUUID(), IBAN, -987.65)
                        .update())
                .isNotNull());

    await().until(() -> finished().stream().anyMatch(s -> !s.getEvents().isEmpty()));
    assertThat(finished().toString()).contains("fraud_check").doesNotContain(IBAN, "987.65");
  }

  /** Grafana, log satırından ize bu kimlikle geçer. */
  @Test
  void logLinesCarryTheTrace(CapturedOutput output) {
    var test = Observation.createNotStarted("test", observations);
    test.observe(() -> LoggerFactory.getLogger(TracingIT.class).info("izli satır"));

    var span = await().until(() -> finished().stream().findFirst(), Optional::isPresent).get();
    assertThat(output.getAll().lines().filter(line -> line.endsWith("izli satır")))
        .singleElement()
        .asString()
        .contains("[" + span.getTraceId() + "-" + span.getSpanId() + "]");
  }

  /** Kubernetes sağlık adresini sürekli sorar; izler bunlarla dolmamalıdır. */
  @Test
  void healthChecksAreNotTraced() throws InterruptedException {
    assertThat(new FraudHttpClient(port).health().status()).isEqualTo(200);

    Thread.sleep(500);
    assertThat(finished()).isEmpty();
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

  @TestConfiguration(proxyBeanMethods = false)
  static class Spans {
    @Bean
    InMemorySpanExporter spanRecorder() {
      return InMemorySpanExporter.create();
    }
  }
}
