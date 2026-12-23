package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.fraudFails;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import io.grpc.Status;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Geçici hatalar gerçek ağ ve gerçek Temporal ile. Bütün beklemeler ve vazgeçme noktaları {@link
 * TransferWorkflowTest} içindedir; burada saat atlanamaz.
 */
class TemporaryFailureIT extends WorkflowScenario {

  private static final ResponseDefinitionBuilder UNAVAILABLE =
      problem(503, "TEMPORARILY_UNAVAILABLE");

  @Test
  void ac08_transferCompletesAfterFraudRecovers() {
    var unavailable = fraudFails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE");
    PARTICIPANTS.answerFraudFirst(unavailable, unavailable);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, FRAUD_CHECK, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE);
    assertThat(transfers.get(id.toString()).json("/status")).isEqualTo("COMPLETED");
  }

  @Test
  void ac10_holdIsReleasedWhenTheAccountServiceStaysUnavailable() {
    PARTICIPANTS.answer(HOLD, UNAVAILABLE);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, HOLD, HOLD, HOLD, RELEASE);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("FAILED");
    assertThat(transfer.json("/failureCode")).isEqualTo("ACCOUNT_UNAVAILABLE");
  }

  @Test
  void paymentIsSentAgainWhenItWasNotProcessed() {
    PARTICIPANTS.answerFirst(PAYMENT, UNAVAILABLE);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, PAYMENT, CAPTURE);
    assertThat(transfers.get(id.toString()).json("/status")).isEqualTo("COMPLETED");
  }

  private UUID runToCompletion() {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }
}
