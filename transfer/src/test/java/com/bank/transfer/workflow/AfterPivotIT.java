package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.transfer.domain.FailureCode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Ödeme sonuçlandıktan sonraki hatalar. Uzun kesintiler {@link TransferWorkflowTest} içindedir. */
@ExtendWith(OutputCaptureExtension.class)
class AfterPivotIT extends WorkflowScenario {

  private static final ResponseDefinitionBuilder UNAVAILABLE =
      problem(503, "TEMPORARILY_UNAVAILABLE");

  @Autowired TransferRecordActivities transferRecord;

  @Test
  void ac21_captureIsRepeatedWhenItsAnswerIsLost() {
    PARTICIPANTS.answerFirst(CAPTURE, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, CAPTURE, NOTIFICATION);
    assertTransfer(id, "COMPLETED", "SENT", false);
  }

  @Test
  void ac22_refusedCaptureIsLeftForReview(CapturedOutput output) {
    PARTICIPANTS.answer(CAPTURE, problem(409, "HOLD_ALREADY_RELEASED"));

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE);
    assertTransfer(id, "PENDING", "PENDING", true);
    assertThat(output.getAll().lines())
        .filteredOn(line -> line.contains(" ERROR ") && line.contains(id.toString()))
        .hasSize(1);
  }

  @Test
  void ac23_customerSeesTheRejectionOnlyAfterTheDelayedRelease() {
    PARTICIPANTS.answer(PAYMENT, problem(422, "FAST_REJECTED"));
    PARTICIPANTS.answerFirst(RELEASE, UNAVAILABLE);
    var statusDuringRelease = statusDuring(RELEASE);

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(statusDuringRelease).containsExactly("PENDING", "PENDING");
    assertTransfer(id, "REJECTED", "SENT", false);
  }

  @Test
  void ac24_completedStatusDoesNotWaitForTheNotification() {
    PARTICIPANTS.answerFirst(NOTIFICATION, UNAVAILABLE);
    var statusDuringNotification = statusDuring(NOTIFICATION);

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(statusDuringNotification).containsExactly("COMPLETED", "COMPLETED");
    assertTransfer(id, "COMPLETED", "SENT", false);
  }

  @Test
  void ac24_abandonedNotificationDoesNotChangeTheResult() {
    PARTICIPANTS.answer(NOTIFICATION, problem(409, "IDEMPOTENCY_CONFLICT"));

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertTransfer(id, "COMPLETED", "FAILED", false);
  }

  /** İşaret "ilerleyemiyor" demektir (contracts/transfer.yaml); sonuçlanan havalede kalmaz. */
  @Test
  void attentionEndsWhenTheTransferIsFinished() {
    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    transferRecord.requireAttention(id);
    assertTransfer(id, "COMPLETED", "SENT", true);
    transferRecord.complete(id);
    assertTransfer(id, "COMPLETED", "SENT", false);

    transferRecord.requireAttention(id);
    transferRecord.reject(id, FailureCode.FAST_REJECTED);
    assertTransfer(id, "REJECTED", "SENT", false);
  }

  private CopyOnWriteArrayList<String> statusDuring(String operation) {
    var statuses = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      if (call.operation().equals(operation)) {
        statuses.add(transfers.get(call.transferId().toString()).json("/status"));
      }
    });
    return statuses;
  }

  private UUID run(WorkflowExecutionStatus end) {
    var id = startTransfer();
    awaitWorkflow(id, end);
    return id;
  }

  private void assertTransfer(UUID id, String status, String notification, boolean attention) {
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo(status);
    assertThat(transfer.json("/notificationStatus")).isEqualTo(notification);
    assertThat(transfer.json("/attentionRequired")).isEqualTo(String.valueOf(attention));
  }
}
