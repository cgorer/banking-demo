package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static org.assertj.core.api.Assertions.assertThat;

import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** Kesin retler (SPEC 4.2). Bütün ret kodları {@link TransferWorkflowTest} içindedir. */
class RejectionIT extends WorkflowScenario {

  /** Müşteriye giden bildirimin sonucu ve nedeni. */
  private final List<String> notified = new CopyOnWriteArrayList<>();

  @ParameterizedTest
  @ValueSource(strings = {"FRAUD_LIMIT_EXCEEDED", "FRAUD_BLACKLISTED"})
  void ac03_ac04_fraudRejectionEndsTheTransferBeforeTheHold(String code) {
    PARTICIPANTS.answer(FRAUD_CHECK, problem(422, code));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, NOTIFICATION);
    assertEnded(id, "REJECTED", code);
  }

  @ParameterizedTest
  @ValueSource(strings = {"INSUFFICIENT_FUNDS", "ACCOUNT_NOT_FOUND"})
  void ac05_ac06_accountRejectionEndsTheTransferWithoutPaymentOrRelease(String code) {
    PARTICIPANTS.answer(HOLD, problem(422, code));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, NOTIFICATION);
    assertEnded(id, "REJECTED", code);
  }

  @Test
  void ac07_holdIsReleasedBeforeTheCustomerSeesTheRejection() {
    PARTICIPANTS.answer(PAYMENT, problem(422, "RECEIVER_ACCOUNT_CLOSED"));
    var statusDuringRelease = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      recordNotification(call);
      if (call.operation().equals(RELEASE)) {
        var transfer = transfers.get(call.transferId().toString());
        statusDuringRelease.add(transfer.json("/status"));
      }
    });

    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, RELEASE, NOTIFICATION);
    assertThat(statusDuringRelease).containsExactly("PENDING");
    assertEnded(id, "REJECTED", "RECEIVER_ACCOUNT_CLOSED");
    assertHistoryHasNoCustomerData(id);
  }

  @Test
  void unexpectedFraudAnswerFailsTheTransfer() {
    PARTICIPANTS.answer(FRAUD_CHECK, problem(400, "INVALID_REQUEST"));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, NOTIFICATION);
    assertEnded(id, "FAILED", "INTERNAL_ERROR");
  }

  @Test
  void unexpectedHoldAnswerReleasesAndFailsTheTransfer() {
    PARTICIPANTS.answer(HOLD, problem(400, "INVALID_REQUEST"));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, RELEASE, NOTIFICATION);
    assertEnded(id, "FAILED", "INTERNAL_ERROR");
  }

  @Test
  void unexpectedPaymentAnswerIsLeftForReviewWithTheHoldInPlace() {
    PARTICIPANTS.answer(PAYMENT, problem(409, "IDEMPOTENCY_CONFLICT"));

    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("PENDING");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("true");
  }

  private UUID runToCompletion() {
    PARTICIPANTS.onCall(this::recordNotification);
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }

  private void recordNotification(FakeParticipants.Call call) {
    if (call.operation().equals(NOTIFICATION)) {
      var body = JsonMapper.shared().readTree(call.body());
      notified.add(body.at("/outcome").asString() + " " + body.at("/failureCode").asString());
    }
  }

  private void assertEnded(UUID id, String status, String failureCode) {
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo(status);
    assertThat(transfer.json("/failureCode")).isEqualTo(failureCode);
    assertThat(transfer.json("/notificationStatus")).isEqualTo("SENT");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
    assertThat(notified).containsExactly(status + " " + failureCode);
  }
}
