package com.bank.notification;

import static com.bank.notification.TransferEvents.RECEIVER;
import static com.bank.notification.TransferEvents.SENDER;
import static com.bank.notification.TransferEvents.TOPIC;
import static com.bank.notification.TransferEvents.finished;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Veritabanını kapattığı için diğer testlerle paylaşmaz. */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class DatabaseDownIT {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

  @Container @ServiceConnection
  static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired KafkaAdmin admin;

  @AfterEach
  void openTheDatabase() throws Exception {
    allowConnections(true);
  }

  @Test
  void ac58_eventWaitsForTheDatabaseInsteadOfBeingLost(CapturedOutput output) throws Exception {
    var transferId = UUID.randomUUID();
    var next = UUID.randomUUID();
    allowConnections(false);

    kafka.send(finished(transferId, "100.00", "COMPLETED", null)).join();
    kafka.send(finished(next, "100.00", "COMPLETED", null)).join();
    await().atMost(Duration.ofSeconds(30)).until(() -> retriesOf(transferId, output).size() >= 2);
    allowConnections(true);

    await()
        .atMost(Duration.ofSeconds(30))
        // Bağlantı havuzu veritabanının açıldığını hemen fark etmez.
        .ignoreExceptions()
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql("SELECT transfer_id FROM notification WHERE transfer_id IN (?, ?)")
                        .params(transferId, next)
                        .query(UUID.class)
                        .list())
                .containsExactlyInAnyOrder(transferId, next));
    try (var kafkaAdmin = Admin.create(admin.getConfigurationProperties())) {
      assertThat(kafkaAdmin.listTopics().names().get()).containsExactly(TOPIC);
    }
    assertThat(output.getAll()).doesNotContain(SENDER, RECEIVER);
  }

  private static List<String> retriesOf(UUID transferId, CapturedOutput output) {
    return output
        .getAll()
        .lines()
        .filter(line -> line.contains("WARN") && line.contains(transferId.toString()))
        .toList();
  }

  @Test
  void healthIsDownWithoutTheDatabase() throws Exception {
    var notifications = new NotificationHttpClient(port);

    allowConnections(false);

    await().atMost(Duration.ofSeconds(15)).until(() -> notifications.health().status() == 503);
    assertThat(notifications.health().json("/status")).isEqualTo("DOWN");
  }

  /** Konteyner durdurulmaz: boşa çıkan portu başka bir testin veritabanı alabilir. */
  private static void allowConnections(boolean allowed) throws Exception {
    var result =
        POSTGRES.execInContainer(
            "psql",
            "--username=" + POSTGRES.getUsername(),
            "--dbname=postgres",
            "--set=ON_ERROR_STOP=1",
            "--command=ALTER DATABASE test ALLOW_CONNECTIONS " + allowed,
            "--command=SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                + " WHERE datname = 'test'");
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
  }
}
