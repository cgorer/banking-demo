package com.bank.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.client.WorkflowClient;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Workflow çalıştırılmaz; havale kaydı ve başlatılması sınanır. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "transfer.worker-enabled=false")
@Import(InfrastructureTestConfiguration.class)
class TransferApiIT {

  private static final String SENDER = "TR060006200000000000001001";
  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String VALID_BODY =
      "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"100.00\"}"
          .formatted(SENDER, RECEIVER);

  private static final String TOO_LONG_KEY =
      "0123456789012345678901234567890123456789012345678901234567890123456789"
          + "0123456789012345678901234567890";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired WorkflowClient temporal;

  private TransferClient transfers;
  private final String key = UUID.randomUUID().toString();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM transfer").update();
    transfers = new TransferClient(port);
  }

  @Test
  void newTransferIsAcceptedAsPending() {
    var response = transfers.create(key, SENDER, RECEIVER, "100.00");

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.json("/senderIban")).isEqualTo(SENDER);
    assertThat(response.json("/receiverIban")).isEqualTo(RECEIVER);
    assertThat(response.json("/amount")).isEqualTo("100.00");
    assertThat(response.json("/status")).isEqualTo("PENDING");
    assertThat(response.json("/notificationStatus")).isEqualTo("PENDING");
    assertThat(response.json("/attentionRequired")).isEqualTo("false");
  }

  @Test
  void newTransferStartsItsWorkflow() {
    var transferId = transfers.create(key, SENDER, RECEIVER, "100.00").json("/transferId");

    assertThat(temporal.newUntypedWorkflowStub("transfer-" + transferId).describe().getStatus())
        .isEqualTo(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING);
    assertThat(jdbc.sql("SELECT workflow_started FROM transfer").query(Boolean.class).single())
        .isTrue();
  }

  @ParameterizedTest
  @CsvSource({"100,100.00", "100.5,100.50", "0.01,0.01", "50000.01,50000.01"})
  void amountIsReturnedWithTwoDecimals(String requested, String returned) {
    var response = transfers.create(key, SENDER, RECEIVER, requested);

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.json("/amount")).isEqualTo(returned);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "not json",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\"}",
        "{\"senderIban\":\"TR070006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR550006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\",\"amount\":100.25}"
      })
  void ac02_invalidBodyIsRejectedWithoutBeingStored(String body) {
    assertRejectedWithoutRecord(transfers.send(key, body));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "0.00", "-1", "-1.00", "100.001", "1,5", "1e3", "01", ""})
  void ac02_invalidAmountIsRejectedWithoutBeingStored(String amount) {
    assertRejectedWithoutRecord(transfers.create(key, SENDER, RECEIVER, amount));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", TOO_LONG_KEY})
  void ac02_missingOrInvalidIdempotencyKeyIsRejected(String invalidKey) {
    assertRejectedWithoutRecord(transfers.send(invalidKey, VALID_BODY));
  }

  @Test
  void longestAllowedIdempotencyKeyIsAccepted() {
    assertThat(transfers.send("k".repeat(100), VALID_BODY).status()).isEqualTo(202);
  }

  @ParameterizedTest
  @ValueSource(strings = {"100.00", "100", "100.0"})
  void ac25_repeatedRequestReturnsTheFirstTransfer(String sameAmount) {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");

    var second = transfers.create(key, SENDER, RECEIVER, sameAmount);

    assertThat(second).isEqualTo(first);
    assertThat(count("transfer")).isEqualTo(1);
  }

  @Test
  void ac25_repeatedRequestReturnsTheCurrentStatus() {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");
    jdbc.sql("UPDATE transfer SET status = 'REJECTED', failure_code = 'INSUFFICIENT_FUNDS'")
        .update();

    var second = transfers.create(key, SENDER, RECEIVER, "100.00");

    assertThat(second.status()).isEqualTo(202);
    assertThat(second.json("/transferId")).isEqualTo(first.json("/transferId"));
    assertThat(second.json("/status")).isEqualTo("REJECTED");
    assertThat(second.json("/failureCode")).isEqualTo("INSUFFICIENT_FUNDS");
  }

  @Test
  void sameContentWithAnotherKeyIsANewTransfer() {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");
    var second = transfers.create(key + "-2", SENDER, RECEIVER, "100.00");

    assertThat(second.json("/transferId")).isNotEqualTo(first.json("/transferId"));
    assertThat(count("transfer")).isEqualTo(2);
  }

  @Test
  void ac26_concurrentRequestsWithTheSameKeyStartOneWorkflow() throws Exception {
    var marker =
        "transfer-" + transfers.create(key + "-0", SENDER, RECEIVER, "100.00").json("/transferId");
    Callable<TransferClient.Response> call =
        () -> transfers.create(key, SENDER, RECEIVER, "100.00");
    var transferIds = new HashSet<String>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList());

      for (var result : results) {
        assertThat(result.get().status()).isEqualTo(202);
        transferIds.add(result.get().json("/transferId"));
      }
    }
    assertThat(transferIds).hasSize(1);
    assertThat(count("transfer")).isEqualTo(2);
    var expected = "transfer-" + transferIds.iterator().next();
    await()
        .during(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(workflowsStartedAfter(marker)).containsExactly(expected));
  }

  @ParameterizedTest
  @CsvSource({
    SENDER + "," + RECEIVER + ",200.00",
    SENDER + ",TR270006400000000000002002,100.00",
    "TR330006100519786457841326," + RECEIVER + ",100.00"
  })
  void ac27_sameKeyWithDifferentContentIsAConflict(String sender, String receiver, String amount) {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");

    var second = transfers.create(key, sender, receiver, amount);

    assertThat(second.status()).isEqualTo(409);
    assertThat(second.json("/code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(transfers.get(first.json("/transferId")).body()).isEqualTo(first.body());
    assertThat(count("transfer")).isEqualTo(1);
  }

  @Test
  void getReturnsTheCurrentStateOfTheTransfer() {
    var created = transfers.create(key, SENDER, RECEIVER, "100.00");
    jdbc.sql(
            """
            UPDATE transfer
            SET status = 'COMPLETED', notification_status = 'SENT', attention_required = true
            """)
        .update();

    var response = transfers.get(created.json("/transferId"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/transferId")).isEqualTo(created.json("/transferId"));
    assertThat(response.json("/status")).isEqualTo("COMPLETED");
    assertThat(response.json("/notificationStatus")).isEqualTo("SENT");
    assertThat(response.json("/attentionRequired")).isEqualTo("true");
  }

  @Test
  void unknownTransferIsNotFound() {
    var response = transfers.get(UUID.randomUUID().toString());

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.json("/code")).isEqualTo("TRANSFER_NOT_FOUND");
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1"})
  void malformedTransferIdIsRejected(String malformedId) {
    var response = transfers.get(malformedId);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  private void assertRejectedWithoutRecord(TransferClient.Response response) {
    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(count("transfer")).isZero();
  }

  /**
   * Temporal'ın listesi gecikmelidir: önceki testlerin workflow'ları listeye bu test sürerken
   * girebilir. Bu yüzden listedeki değişime değil, başlama zamanına bakılır.
   */
  private Set<String> workflowsStartedAfter(String marker) {
    var startedAt = temporal.newUntypedWorkflowStub(marker).describe().getStartTime();
    return temporal
        .listExecutions(
            "WorkflowType = 'TransferWorkflow' AND StartTime >= '%s'".formatted(startedAt))
        .map(workflow -> workflow.getExecution().getWorkflowId())
        .filter(id -> !id.equals(marker))
        .collect(Collectors.toSet());
  }

  private int count(String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }
}
