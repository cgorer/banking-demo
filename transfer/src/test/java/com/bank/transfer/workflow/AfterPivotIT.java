package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.losesTheAnswer;
import static com.bank.transfer.workflow.FakeParticipants.rejects;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.transfer.domain.FailureCode;
import io.grpc.Status;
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

  @Autowired TransferRecordActivities transferRecord;

  @Test
  void ac21_captureIsRepeatedWhenItsAnswerIsLost() {
    PARTICIPANTS.answerFirst(CAPTURE, losesTheAnswer());

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, CAPTURE);
    assertTransfer(id, "COMPLETED", false);
  }

  @Test
  void ac22_refusedCaptureIsLeftForReview(CapturedOutput output) {
    PARTICIPANTS.answer(CAPTURE, fails(Status.Code.FAILED_PRECONDITION, "HOLD_ALREADY_RELEASED"));

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE);
    assertTransfer(id, "PENDING", true);
    assertThat(output.getAll().lines())
        .filteredOn(line -> line.contains(" ERROR ") && line.contains(id.toString()))
        .hasSize(1);
  }

  @Test
  void ac23_customerSeesTheRejectionOnlyAfterTheDelayedRelease() {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.FAST_REJECTED));
    PARTICIPANTS.answerFirst(RELEASE, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));
    var statusDuringRelease = statusDuring(RELEASE);

    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(statusDuringRelease).containsExactly("PENDING", "PENDING");
    assertTransfer(id, "REJECTED", false);
  }

  /** İşaret "ilerleyemiyor" demektir (contracts/transfer.yaml); sonuçlanan havalede kalmaz. */
  @Test
  void attentionEndsWhenTheTransferIsFinished() {
    var id = run(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    transferRecord.requireAttention(id);
    assertTransfer(id, "COMPLETED", true);
    transferRecord.complete(id);
    assertTransfer(id, "COMPLETED", false);

    transferRecord.requireAttention(id);
    transferRecord.reject(id, FailureCode.FAST_REJECTED);
    assertTransfer(id, "REJECTED", false);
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

  private void assertTransfer(UUID id, String status, boolean attention) {
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo(status);
    assertThat(transfer.json("/attentionRequired")).isEqualTo(String.valueOf(attention));
  }
}
