package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.outsideContract;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.bank.transfer.workflow.FakeParticipants.success;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.failure.ApplicationFailure;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/** Cevabı gelmeyen çağrılar (SPEC 4.3): işin yapılıp yapılmadığı bilinmez. */
class UncertainPaymentIT extends WorkflowScenario {

  private static final ResponseDefinitionBuilder NO_ANSWER =
      aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER);
  private static final ResponseDefinitionBuilder UNAVAILABLE =
      problem(503, "TEMPORARILY_UNAVAILABLE");
  private static final ResponseDefinitionBuilder ACCEPTED = success("status", "ACCEPTED");
  private static final ResponseDefinitionBuilder STORED_REJECTION =
      aResponse()
          .withHeader("Content-Type", "application/json")
          .withBody(
              "{\"transferId\":\"{{request.pathSegments.[1]}}\",\"status\":\"REJECTED\","
                  + "\"rejectionCode\":\"FAST_REJECTED\"}");

  @Autowired PaymentActivities activities;

  @Test
  void ac13_holdIsRequestedAgainWhenItsAnswerIsLost() {
    PARTICIPANTS.answerFirst(HOLD, NO_ANSWER);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, HOLD, PAYMENT, CAPTURE, NOTIFICATION);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac14_acceptedPaymentIsNotSentAgain() {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, ACCEPTED);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE, NOTIFICATION);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac15_lostPaymentIsSentAgainWithTheSameId() {
    PARTICIPANTS.answerFirst(PAYMENT, NO_ANSWER);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, PAYMENT, CAPTURE, NOTIFICATION);
    assertStatus(id, "COMPLETED");
  }

  /** Kesin cevap yokken bloke yerinde kalır; karşı banka düzelince havale kendiliğinden biter. */
  @Test
  void ac16_holdStaysWhileTheOtherBankIsUnavailable() {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, UNAVAILABLE);

    var id = startTransfer();
    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> PARTICIPANTS.callsFor(id).stream().filter(QUERY::equals).count() >= 3);

    assertThat(PARTICIPANTS.callsFor(id)).doesNotContain(RELEASE, CAPTURE);
    assertStatus(id, "PENDING");
    PARTICIPANTS.answer(QUERY, ACCEPTED);
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac18_holdIsReleasedWhenTheOtherBankTurnsOutToHaveRejected() {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, STORED_REJECTION);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, RELEASE, NOTIFICATION);
    assertStatus(id, "REJECTED");
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 502, 503})
  void ac19_errorThatDoesNotProveAnythingIsFollowedByAQuery(int status) {
    PARTICIPANTS.answer(PAYMENT, outsideContract(status));
    PARTICIPANTS.answer(QUERY, ACCEPTED);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE, NOTIFICATION);
  }

  /** Hata, Temporal'ın yeniden denemesi demektir; dönen değer ise havalenin sonucunu belirler. */
  @Test
  void onlyAClearDecisionResolvesThePayment() {
    var id = runToCompletion();

    for (var answer :
        List.of(UNAVAILABLE, NO_ANSWER, outsideContract(500), problem(400, "INVALID_REQUEST"))) {
      PARTICIPANTS.answer(QUERY, answer);
      assertUnresolved(id);
    }

    PARTICIPANTS.answer(QUERY, problem(404, "PAYMENT_NOT_FOUND"));
    for (var answer :
        List.of(
            UNAVAILABLE,
            NO_ANSWER,
            outsideContract(422),
            problem(400, "INVALID_REQUEST"),
            problem(409, "IDEMPOTENCY_CONFLICT"))) {
      PARTICIPANTS.answer(PAYMENT, answer);
      assertUnresolved(id);
    }

    PARTICIPANTS.answer(PAYMENT, problem(422, "RECEIVER_ACCOUNT_CLOSED"));
    assertThat(activities.resolvePayment(id))
        .isEqualTo(new StepResult(422, "RECEIVER_ACCOUNT_CLOSED"));
  }

  private void assertUnresolved(UUID id) {
    assertThatThrownBy(() -> activities.resolvePayment(id)).isInstanceOf(ApplicationFailure.class);
  }

  private UUID runToCompletion() {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }

  private void assertStatus(UUID id, String status) {
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo(status);
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
  }
}
