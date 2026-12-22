package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.bank.transfer.workflow.FakeParticipants.success;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Paketlenmiş uygulama, uzak çağrıların cevabını beklerken {@code SIGKILL} ile öldürülür ve yeniden
 * açılır (SPEC-temporal 3.7). Her havale başka bir adımda yakalanır; hepsi aynı çökmeyi yaşar.
 */
class CrashRecoveryIT {

  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");
  private static final GenericContainer<?> TEMPORAL =
      new GenericContainer<>("temporalio/temporal:1.11.0")
          .withCommand("server", "start-dev", "--ip", "0.0.0.0", "--headless")
          .withExposedPorts(7233)
          .waitingFor(Wait.forSuccessfulCommand("temporal operator cluster health"));
  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();

  private static final CountDownLatch REACHED_THE_CRASH =
      new CountDownLatch(InterruptedTransfer.values().length);
  private static final CountDownLatch CRASHED = new CountDownLatch(1);
  private static final Map<UUID, Long> RESUMED_AT = new ConcurrentHashMap<>();

  private static JdbcClient jdbc;
  private static List<String> command;
  private static Process application;
  private static long restartedAt;

  /** Çökme anında cevabı beklenen çağrı ve havalenin bütün çağrıları, çökmeden öncekiler dahil. */
  private enum InterruptedTransfer {
    AC35_FRAUD(FRAUD_CHECK, FRAUD_CHECK, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION),
    AC35_HOLD(HOLD, FRAUD_CHECK, HOLD, HOLD, PAYMENT, CAPTURE, NOTIFICATION),
    AC33_ACCEPTED_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE, NOTIFICATION),
    AC34_LOST_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, PAYMENT, CAPTURE, NOTIFICATION),
    AC35_CAPTURE(CAPTURE, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, CAPTURE, NOTIFICATION),
    AC35_NOTIFICATION(
        NOTIFICATION, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION, NOTIFICATION),
    AC35_RELEASE(RELEASE, FRAUD_CHECK, HOLD, PAYMENT, RELEASE, RELEASE, NOTIFICATION);

    private final UUID id = UUID.randomUUID();
    private final String interruptedCall;
    private final List<String> calls;

    InterruptedTransfer(String interruptedCall, String... calls) {
      this.interruptedCall = interruptedCall;
      this.calls = List.of(calls);
    }

    private String only(String operation) {
      return operation.replace("{transferId}", id.toString());
    }
  }

  @BeforeAll
  static void crashAndRestart() throws Exception {
    POSTGRES.start();
    TEMPORAL.start();
    jdbc =
        JdbcClient.create(
            new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    command = command();
    PARTICIPANTS.reset();
    PARTICIPANTS.answer(
        InterruptedTransfer.AC33_ACCEPTED_PAYMENT.only(QUERY), success("status", "ACCEPTED"));
    PARTICIPANTS.answer(
        InterruptedTransfer.AC35_RELEASE.only(PAYMENT), problem(422, "FAST_REJECTED"));
    PARTICIPANTS.onCall(CrashRecoveryIT::holdTheAnswerUntilTheCrash);

    startApplication("before-crash");
    for (var transfer : InterruptedTransfer.values()) {
      save(transfer.id);
    }
    assertThat(REACHED_THE_CRASH.await(30, TimeUnit.SECONDS)).isTrue();
    application.destroyForcibly().waitFor();
    CRASHED.countDown();

    restartedAt = System.nanoTime();
    startApplication("after-crash");
  }

  @AfterAll
  static void stop() {
    CRASHED.countDown();
    if (application != null) {
      application.destroyForcibly();
    }
    PARTICIPANTS.shutdown();
    TEMPORAL.stop();
    POSTGRES.stop();
  }

  @ParameterizedTest
  @EnumSource
  void ac33_ac34_ac35_transferEndsAsIfThereWereNoCrash(InterruptedTransfer transfer) {
    await().atMost(Duration.ofSeconds(60)).until(() -> stateOf(transfer.id).endsWith("SENT"));

    assertThat(PARTICIPANTS.callsFor(transfer.id)).isEqualTo(transfer.calls);
    assertThat(stateOf(transfer.id))
        .isEqualTo(
            transfer == InterruptedTransfer.AC35_RELEASE
                ? "REJECTED FAST_REJECTED SENT"
                : "COMPLETED - SENT");
    assertThat(Duration.ofNanos(RESUMED_AT.get(transfer.id) - restartedAt))
        .isLessThan(Duration.ofSeconds(30));
  }

  /** İstek katılımcıya ulaşmıştır, cevabı uygulamaya hiç ulaşmaz. */
  private static void holdTheAnswerUntilTheCrash(FakeParticipants.Call call) {
    if (CRASHED.getCount() == 0) {
      RESUMED_AT.putIfAbsent(call.transferId(), System.nanoTime());
      return;
    }
    for (var transfer : InterruptedTransfer.values()) {
      if (transfer.id.equals(call.transferId())
          && transfer.interruptedCall.equals(call.operation())) {
        REACHED_THE_CRASH.countDown();
        try {
          CRASHED.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  private static List<String> command() throws IOException {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-jar");
    try (var jars = Files.newDirectoryStream(Path.of("target"), "transfer-*.jar")) {
      command.add(jars.iterator().next().toString());
    }
    PARTICIPANTS.register((name, value) -> command.add("--" + name + "=" + value.get()));
    // Bekletilen cevaplar, bütün havaleler yakalanana kadar zaman aşımına uğramasın.
    for (var name : List.of("account", "fraud", "fast-gateway", "notification")) {
      command.add("--participants." + name + ".response-timeout=30s");
    }
    command.add("--server.port=0");
    command.add("--spring.datasource.url=" + POSTGRES.getJdbcUrl());
    command.add("--spring.datasource.username=" + POSTGRES.getUsername());
    command.add("--spring.datasource.password=" + POSTGRES.getPassword());
    command.add(
        "--spring.temporal.connection.target="
            + TEMPORAL.getHost()
            + ":"
            + TEMPORAL.getMappedPort(7233));
    return command;
  }

  private static void startApplication(String name) throws IOException {
    var log = Path.of("target", "crash-recovery-" + name + ".log");
    application =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> Files.readString(log).contains("Started TransferApplication"));
  }

  private static void save(UUID id) {
    jdbc.sql(
            """
            INSERT INTO transfer (id, idempotency_key, sender_iban, receiver_iban, amount, status,
                                  notification_status)
            VALUES (:id, :key, 'TR060006200000000000001001', 'TR540006400000000000002001', 100,
                    'PENDING', 'PENDING')
            """)
        .param("id", id)
        .param("key", id.toString())
        .update();
  }

  private static String stateOf(UUID id) {
    return jdbc.sql(
            """
            SELECT concat_ws(' ', status, coalesce(failure_code, '-'), notification_status)
            FROM transfer WHERE id = :id
            """)
        .param("id", id)
        .query(String.class)
        .single();
  }
}
