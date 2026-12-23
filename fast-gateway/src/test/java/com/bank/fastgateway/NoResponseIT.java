package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "simulator.no-response-hold=1s")
@Import(PostgresTestConfiguration.class)
class NoResponseIT {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final Duration PATIENCE = Duration.ofMillis(400);

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired JdbcConnectionDetails database;

  private FastGatewayClient fastGateway;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    fastGateway = new FastGatewayClient(port);
  }

  @Test
  void ac14_acceptedPaymentWithoutAnswerIsFoundLater() {
    fastGateway.setMode(RECEIVER, "ACCEPT_NO_RESPONSE");

    fastGateway.payWithoutAnswer(transferId, RECEIVER, PATIENCE);

    await().atMost(Duration.ofSeconds(5)).until(() -> find().status() == 200);
    assertThat(find().json("/status")).isEqualTo("ACCEPTED");
    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
  }

  @Test
  void ac15_droppedPaymentIsNotFoundAndCanBeSentAgain() {
    fastGateway.setMode(RECEIVER, "DROP_NO_RESPONSE", 1);

    fastGateway.payWithoutAnswer(transferId, RECEIVER, PATIENCE);

    assertThat(find().status()).isEqualTo(404);
    assertThat(fastGateway.pay(transferId, RECEIVER, "100.00").status()).isEqualTo(200);
  }

  /** İstemci sonuna kadar beklese bile aldığı cevap kabul ya da ret sanılamaz. */
  @ParameterizedTest
  @CsvSource({"ACCEPT_NO_RESPONSE,200", "DROP_NO_RESPONSE,404"})
  void holdEndsWithoutADecision(String mode, int laterFindStatus) throws Exception {
    fastGateway.setMode(RECEIVER, mode, 1);

    var response = fastGateway.payAndWaitForever(transferId, RECEIVER);

    assertThat(response.status()).isEqualTo(504);
    assertThat(response.body()).isEmpty();
    assertThat(find().status()).isEqualTo(laterFindStatus);
    assertThat(fastGateway.pay(UUID.randomUUID(), RECEIVER, "100.00").status()).isEqualTo(200);
  }

  /** Varsayılan ayarlarla ayrı bir uygulama açar; bekleyen istek varken kapatır. */
  @Test
  void pendingRequestDoesNotDelayShutdown() throws Exception {
    var application =
        new SpringApplicationBuilder(FastGatewayApplication.class)
            .run(
                "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword());
    try (application;
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var environment = application.getEnvironment();
      assertThat(environment.getRequiredProperty("simulator.no-response-hold", Duration.class))
          .isGreaterThan(Duration.ofSeconds(5));
      var other =
          new FastGatewayClient(
              environment.getRequiredProperty("local.server.port", Integer.class));
      other.setMode(RECEIVER, "ACCEPT_NO_RESPONSE");
      var pending = executor.submit(() -> other.payAndWaitForever(transferId, RECEIVER));
      await().atMost(Duration.ofSeconds(5)).until(() -> find().status() == 200);

      var startedAt = System.nanoTime();
      application.close();

      assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(5));
      assertThatTheResultIsUnknown(pending);
    }
  }

  /** Kapanan Tomcat 504'ü yazamadan bağlantıyı kesebilir; istemci için ikisi de aynı anlamdadır. */
  private static void assertThatTheResultIsUnknown(Future<FastGatewayClient.Response> pending)
      throws Exception {
    try {
      assertThat(pending.get(5, TimeUnit.SECONDS))
          .isEqualTo(new FastGatewayClient.Response(504, ""));
    } catch (ExecutionException e) {
      assertThat(e).hasCauseInstanceOf(IOException.class);
    }
  }

  private FastGatewayClient.Response find() {
    return fastGateway.find(transferId.toString());
  }
}
