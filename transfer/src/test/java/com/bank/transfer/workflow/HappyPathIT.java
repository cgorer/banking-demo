package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bank.transfer.InfrastructureTestConfiguration;
import com.bank.transfer.TransferClient;
import com.github.tomakehurst.wiremock.http.Fault;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.client.WorkflowClient;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(InfrastructureTestConfiguration.class)
class HappyPathIT {

  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();
  private static final String SENDER = "TR060006200000000000001001";
  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String AMOUNT = "123.45";

  @LocalServerPort int port;
  @Autowired WorkflowClient temporal;

  private TransferClient transfers;

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    PARTICIPANTS.register(registry);
  }

  @AfterAll
  static void stopParticipants() {
    PARTICIPANTS.shutdown();
  }

  @BeforeEach
  void setUp() {
    PARTICIPANTS.reset();
    transfers = new TransferClient(port);
  }

  @Test
  void ac01_transferGoesThroughTheFiveStepsInOrder() {
    var id = startTransfer();

    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("COMPLETED");
    assertThat(transfer.json("/notificationStatus")).isEqualTo("SENT");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
  }

  @Test
  void transferIsCompletedBeforeTheCustomerIsNotified() {
    var statusDuringCall = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      var transfer = transfers.get(call.transferId().toString());
      statusDuringCall.add(transfer.json("/status") + " " + transfer.json("/notificationStatus"));
    });

    awaitWorkflow(startTransfer(), WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(statusDuringCall)
        .containsExactly(
            "PENDING PENDING",
            "PENDING PENDING",
            "PENDING PENDING",
            "PENDING PENDING",
            "COMPLETED PENDING");
  }

  /** Temporal arayüzünü açan herkes geçmişi görür. */
  @Test
  void ac41_historyOfACompletedTransferHasNoCustomerData() {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    var history = temporal.fetchHistory("transfer-" + id).getEvents().toString();

    assertThat(history).contains(id.toString()).doesNotContain(SENDER, RECEIVER, AMOUNT);
  }

  /** Hata yolları eklenene kadar (#13-#16) havale durur; bloke kalkmaz, ödeme yinelenmez. */
  @Test
  void paymentWithoutAClearAnswerIsLeftForReview() {
    PARTICIPANTS.answer(PAYMENT, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("PENDING");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("true");
  }

  private UUID startTransfer() {
    var response = transfers.create(UUID.randomUUID().toString(), SENDER, RECEIVER, AMOUNT);
    assertThat(response.status()).isEqualTo(202);
    return UUID.fromString(response.json("/transferId"));
  }

  private void awaitWorkflow(UUID transferId, WorkflowExecutionStatus status) {
    var workflow = temporal.newUntypedWorkflowStub("transfer-" + transferId);
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(50))
        .untilAsserted(() -> assertThat(workflow.describe().getStatus()).isEqualTo(status));
  }
}
