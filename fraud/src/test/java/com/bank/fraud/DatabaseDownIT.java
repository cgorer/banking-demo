package com.bank.fraud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.grpc.Status;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Veritabanını kapattığı için diğer testlerle paylaşmaz. */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class DatabaseDownIT {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

  private static final String RECEIVER = "TR540006400000000000002001";

  @LocalServerPort int port;
  @LocalGrpcServerPort int grpcPort;

  @Test
  void answersTemporarilyUnavailableBeforeTheCallerTimesOut() throws Exception {
    var fraud = new FraudCheckClient(port);
    assertThat(fraud.check(UUID.randomUUID(), RECEIVER, "100.00").status()).isEqualTo(200);
    refuseConnections();
    await().atMost(Duration.ofSeconds(15)).until(() -> fraud.health().status() == 503);
    assertThat(fraud.health().json("/status")).isEqualTo("DOWN");

    var startedAt = System.nanoTime();
    var response = fraud.check(UUID.randomUUID(), RECEIVER, "100.00");
    var elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

    assertThat(response.status()).isEqualTo(503);
    assertThat(response.json("/code")).isEqualTo("TEMPORARILY_UNAVAILABLE");
    assertThat(elapsed).isLessThan(Duration.ofSeconds(2));

    try (var grpc = new FraudGrpcClient(grpcPort)) {
      startedAt = System.nanoTime();
      var failure =
          FraudGrpcClient.failureOf(() -> grpc.check(UUID.randomUUID(), RECEIVER, "100.00"));
      elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

      assertThat(failure).matches(f -> f.is(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));
      assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
    }
  }

  /** Konteyner durdurulmaz: boşa çıkan portu başka bir testin veritabanı alabilir. */
  private static void refuseConnections() throws Exception {
    var result =
        POSTGRES.execInContainer(
            "psql",
            "--username=" + POSTGRES.getUsername(),
            "--dbname=postgres",
            "--set=ON_ERROR_STOP=1",
            "--command=ALTER DATABASE test ALLOW_CONNECTIONS false",
            "--command=SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                + " WHERE datname = 'test'");
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
  }
}
