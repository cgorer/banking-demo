package com.bank.notification;

import static com.bank.notification.NotificationClient.body;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(InfrastructureTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class NotificationIT {

  private static final String SENDER = "TR060006200000000000001001";
  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String COMPLETED = body(RECEIVER, "1250.00", "COMPLETED", null);

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  private NotificationClient notifications;
  private final String transferId = UUID.randomUUID().toString();

  @BeforeEach
  void setUp() {
    notifications = new NotificationClient(port);
  }

  @Test
  void successIsRecordedAsACustomerMessage() {
    var response = notifications.send(transferId, COMPLETED);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/transferId")).isEqualTo(transferId);
    assertThat(response.json("/status")).isEqualTo("SENT");
    assertThat(savedMessages())
        .containsExactly("TR54 **** 2001 hesabına 1.250,00 TL FAST havaleniz gönderildi.");
  }

  @ParameterizedTest
  @CsvSource({"REJECTED,INSUFFICIENT_FUNDS", "FAILED,FAST_UNAVAILABLE"})
  void failureIsRecordedWithoutMoneyLeavingTheAccount(String outcome, String failureCode) {
    var response = notifications.send(transferId, body(RECEIVER, "100.00", outcome, failureCode));

    assertThat(response.status()).isEqualTo(200);
    assertThat(savedMessages())
        .singleElement()
        .asString()
        .contains("yapılamadı", "Hesabınızdan para düşmedi.");
  }

  @Test
  void logsOnceWithTransferIdAndMaskedIbans(CapturedOutput output) {
    notifications.send(transferId, COMPLETED);
    notifications.send(transferId, COMPLETED);

    assertThat(output.getOut().lines().filter(line -> line.contains(transferId)))
        .singleElement()
        .asString()
        .contains("INFO", "TR06 **** 1001", "TR54 **** 2001", "COMPLETED");
    assertThat(output.getAll()).doesNotContain(SENDER, RECEIVER);
  }

  @Test
  void ac28_repeatedCallReturnsTheSameAnswerAndStoresOneNotification() {
    var first = notifications.send(transferId, COMPLETED);
    var second = notifications.send(transferId, COMPLETED);

    assertThat(first.status()).isEqualTo(200);
    assertThat(second).isEqualTo(first);
    assertThat(savedMessages()).hasSize(1);
  }

  @Test
  void ac28_concurrentIdenticalCallsStoreOneNotification(CapturedOutput output) throws Exception {
    Callable<NotificationClient.Response> call = () -> notifications.send(transferId, COMPLETED);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList())) {
        assertThat(result.get().status()).isEqualTo(200);
      }
    }
    assertThat(savedMessages()).hasSize(1);
    assertThat(output.getOut().lines().filter(line -> line.contains(transferId))).hasSize(1);
  }

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    var first = notifications.send(transferId, COMPLETED);
    var before = savedMessages();

    for (var other :
        List.of(
            body(RECEIVER, "1250.01", "COMPLETED", null),
            body("TR270006400000000000002002", "1250.00", "COMPLETED", null),
            COMPLETED.replace(SENDER, "TR330006100519786457841326"),
            body(RECEIVER, "1250.00", "FAILED", "FAST_UNAVAILABLE"))) {
      var response = notifications.send(transferId, other);

      assertThat(response.status()).as(other).isEqualTo(409);
      assertThat(response.json("/code")).isEqualTo("IDEMPOTENCY_CONFLICT");
    }
    assertThat(savedMessages()).isEqualTo(before);
    assertThat(notifications.send(transferId, COMPLETED)).isEqualTo(first);
  }

  @ParameterizedTest
  @MethodSource("invalidBodies")
  void invalidRequestIsRejectedWithoutBeingStored(String invalidBody) {
    var response = notifications.send(transferId, invalidBody);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedMessages()).isEmpty();
  }

  static List<String> invalidBodies() {
    return List.of(
        "{}",
        "not json",
        body(RECEIVER, "100.00", "COMPLETED", "INSUFFICIENT_FUNDS"),
        body(RECEIVER, "100.00", "REJECTED", null),
        body(RECEIVER, "100.00", "FAILED", null),
        body(RECEIVER, "100.00", "PENDING", null),
        body(RECEIVER, "100.00", "REJECTED", "NO_SUCH_CODE"),
        COMPLETED.replace(",\"failureCode\":null", ""),
        COMPLETED.replace("\"COMPLETED\"", "null"),
        COMPLETED.replace("\"COMPLETED\"", "0"),
        COMPLETED.replace("\"" + SENDER + "\"", "null"),
        body("TR550006400000000000002001", "100.00", "COMPLETED", null),
        body(RECEIVER, "100", "COMPLETED", null),
        body(RECEIVER, "0.00", "COMPLETED", null),
        COMPLETED.replace("\"1250.00\"", "1250.25"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1", "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId) {
    var before = allSaved();

    var response = notifications.send(malformedId, COMPLETED);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(allSaved()).isEqualTo(before);
  }

  private int allSaved() {
    return jdbc.sql("SELECT count(*) FROM notification").query(Integer.class).single();
  }

  private List<String> savedMessages() {
    return jdbc.sql("SELECT message FROM notification WHERE transfer_id = ?")
        .param(UUID.fromString(transferId))
        .query(String.class)
        .list();
  }
}
