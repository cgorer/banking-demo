package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.http.Fault;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class HappyPathIT extends WorkflowScenario {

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

    assertHistoryHasNoCustomerData(id);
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
}
