package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.rejects;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.account.v1.PlaceHoldResponse;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fraud.v1.CheckTransferResponse;
import io.grpc.Status;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Kesin retler (SPEC 4.2). Bütün ret kodları {@link TransferWorkflowTest} içindedir. */
class RejectionIT extends WorkflowScenario {

  @ParameterizedTest
  @EnumSource(
      value = CheckTransferResponse.Rejection.class,
      names = {"FRAUD_LIMIT_EXCEEDED", "FRAUD_BLACKLISTED"})
  void ac03_ac04_fraudRejectionEndsTheTransferBeforeTheHold(
      CheckTransferResponse.Rejection rejection) {
    PARTICIPANTS.answer(FRAUD_CHECK, rejects(rejection));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK);
    assertEnded(id, "REJECTED", rejection.name());
  }

  @ParameterizedTest
  @EnumSource(
      value = PlaceHoldResponse.Rejection.class,
      names = {"INSUFFICIENT_FUNDS", "ACCOUNT_NOT_FOUND"})
  void ac05_ac06_accountRejectionEndsTheTransferWithoutPaymentOrRelease(
      PlaceHoldResponse.Rejection rejection) {
    PARTICIPANTS.answer(HOLD, rejects(rejection));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD);
    assertEnded(id, "REJECTED", rejection.name());
  }

  @Test
  void ac07_holdIsReleasedBeforeTheCustomerSeesTheRejection() {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.RECEIVER_ACCOUNT_CLOSED));
    var statusDuringRelease = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      if (call.operation().equals(RELEASE)) {
        var transfer = transfers.get(call.transferId().toString());
        statusDuringRelease.add(transfer.json("/status"));
      }
    });

    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT, RELEASE);
    assertThat(statusDuringRelease).containsExactly("PENDING");
    assertEnded(id, "REJECTED", "RECEIVER_ACCOUNT_CLOSED");
    assertHistoryHasNoCustomerData(id);
  }

  @Test
  void unexpectedFraudAnswerFailsTheTransfer() {
    PARTICIPANTS.answer(FRAUD_CHECK, fails(Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST"));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK);
    assertEnded(id, "FAILED", "INTERNAL_ERROR");
  }

  @Test
  void unexpectedHoldAnswerReleasesAndFailsTheTransfer() {
    PARTICIPANTS.answer(HOLD, fails(Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST"));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, RELEASE);
    assertEnded(id, "FAILED", "INTERNAL_ERROR");
  }

  @Test
  void unexpectedPaymentAnswerIsLeftForReviewWithTheHoldInPlace() {
    PARTICIPANTS.answer(PAYMENT, fails(Status.Code.FAILED_PRECONDITION, "IDEMPOTENCY_CONFLICT"));

    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("PENDING");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("true");
  }

  private UUID runToCompletion() {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }

  private void assertEnded(UUID id, String status, String failureCode) {
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo(status);
    assertThat(transfer.json("/failureCode")).isEqualTo(failureCode);
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
    assertThat(eventsOf(id)).containsExactly(status + " " + failureCode);
  }
}
