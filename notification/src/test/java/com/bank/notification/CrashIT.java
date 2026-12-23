package com.bank.notification;

import static com.bank.notification.TransferEvents.TOPIC;
import static com.bank.notification.TransferEvents.finished;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.GroupListing;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Paketlenmiş uygulama ayrı bir süreçte açılır ve {@code SIGKILL} ile öldürülür. */
@Testcontainers
class CrashIT {

  @Container
  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

  @Container private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

  private final List<Process> processes = new ArrayList<>();
  private Admin admin;

  @BeforeEach
  void connect() {
    admin =
        Admin.create(
            Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()));
  }

  @AfterEach
  void stop() {
    processes.forEach(Process::destroyForcibly);
    admin.close();
  }

  /**
   * İki olay birlikte okunur. İkincisinin kaydı bekletilirken birincisi yazılmıştır ama okuma
   * konumu ilerlememiştir; uygulama tam bu anda ölür.
   */
  @Test
  void ac55_eventIsReadAgainWhenTheApplicationDiesBeforeMovingItsPosition() throws Exception {
    var written = UUID.randomUUID();
    var interrupted = UUID.randomUUID();

    // Topic, uygulama açıldıktan sonra oluşur; gerçek ortamda da ilk olayla birlikte açılır.
    var application = start("crash-before");
    await().atMost(Duration.ofSeconds(30)).until(() -> groupState() == GroupState.STABLE);
    assertThat(admin.listTopics().names().get()).doesNotContain(TOPIC);
    try (var blocker = POSTGRES.createConnection("")) {
      reserve(blocker, interrupted);
      createTopicAndPublish(written, interrupted);
      await().atMost(Duration.ofSeconds(30)).until(() -> notificationsOf(written) == 1);

      assertThat(position()).isNull();
      application.destroyForcibly().waitFor();
      blocker.rollback();
    }

    start("crash-after");

    await().atMost(Duration.ofSeconds(60)).until(() -> Long.valueOf(2).equals(position()));
    assertThat(notificationsOf(written)).isEqualTo(1);
    assertThat(notificationsOf(interrupted)).isEqualTo(1);
  }

  private void createTopicAndPublish(UUID... transferIds) throws Exception {
    // İkisi de tek seferde okunsun diye tek istekte yazılırlar.
    var settings =
        Map.<String, Object>of(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
            KAFKA.getBootstrapServers(),
            ProducerConfig.LINGER_MS_CONFIG,
            1000);
    admin.createTopics(List.of(new NewTopic(TOPIC, 3, (short) 1))).all().get();
    try (var producer =
        new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer())) {
      for (var id : transferIds) {
        producer.send(finished(id, "100.00", "COMPLETED", null));
      }
    }
  }

  /** Commit edilmemiş kayıt, aynı kimliği yazmak isteyen uygulamayı bekletir. */
  private static void reserve(Connection connection, UUID transferId) throws SQLException {
    connection.setAutoCommit(false);
    try (var insert =
        connection.prepareStatement(
            """
            INSERT INTO notification
                (transfer_id, sender_iban, receiver_iban, amount, outcome, message)
            VALUES (?, 'x', 'x', 1, 'COMPLETED', 'x')
            """)) {
      insert.setObject(1, transferId);
      insert.executeUpdate();
    }
  }

  /**
   * @return consumer group'un kaydettiği okuma konumu; hiç kaydetmediyse {@code null}
   */
  private Long position() throws Exception {
    var offsets =
        admin.listConsumerGroupOffsets("notification").partitionsToOffsetAndMetadata().get();
    var offset = offsets.get(new TopicPartition(TOPIC, 0));
    return offset == null ? null : offset.offset();
  }

  private GroupState groupState() throws Exception {
    var groups = admin.listGroups().all().get();
    return groups.stream()
        .filter(group -> group.groupId().equals("notification"))
        .findFirst()
        .flatMap(GroupListing::groupState)
        .orElse(null);
  }

  private static int notificationsOf(UUID transferId) throws SQLException {
    try (var connection = POSTGRES.createConnection("");
        var query =
            connection.prepareStatement(
                "SELECT count(*) FROM notification WHERE transfer_id = ?")) {
      query.setObject(1, transferId);
      try (var rows = query.executeQuery()) {
        rows.next();
        return rows.getInt(1);
      }
    }
  }

  private Process start(String name) throws IOException {
    var log = Path.of("target", name + ".log");
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                jar().toString(),
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                // Kafka ölen uygulamanın partition'larını bu süre sonunda devreder; varsayılan 45
                // sn.
                "--spring.kafka.consumer.properties[session.timeout.ms]=6000")
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    processes.add(process);
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> Files.readString(log).contains("Started NotificationApplication"));
    return process;
  }

  private static Path jar() throws IOException {
    try (var jars = Files.newDirectoryStream(Path.of("target"), "notification-*.jar")) {
      return jars.iterator().next();
    }
  }
}
