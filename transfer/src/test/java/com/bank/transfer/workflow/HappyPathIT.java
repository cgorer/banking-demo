package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static org.assertj.core.api.Assertions.assertThat;

import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class HappyPathIT extends WorkflowScenario {

  @Test
  void ac01_transferGoesThroughTheFourStepsInOrder() {
    var id = startTransfer();

    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("COMPLETED");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
    assertThat(eventsOf(id)).containsExactly("COMPLETED");
  }

  @Test
  void transferIsNotCompletedBeforeTheLastStepSucceeds() {
    var statusDuringCall = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(
        call -> statusDuringCall.add(transfers.get(call.transferId().toString()).json("/status")));

    awaitWorkflow(startTransfer(), WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertThat(statusDuringCall).containsExactly("PENDING", "PENDING", "PENDING", "PENDING");
  }

  /** Temporal arayüzünü açan herkes geçmişi görür. */
  @Test
  void ac41_historyOfACompletedTransferHasNoCustomerData() {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);

    assertHistoryHasNoCustomerData(id);
  }
}
