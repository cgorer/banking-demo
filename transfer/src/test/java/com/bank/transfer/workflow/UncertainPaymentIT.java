package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT_NOT_FOUND;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.STORED_ACCEPTANCE;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.failsWithoutDetail;
import static com.bank.transfer.workflow.FakeParticipants.losesTheAnswer;
import static com.bank.transfer.workflow.FakeParticipants.rejects;
import static com.bank.transfer.workflow.FakeParticipants.storedRejection;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.transfer.workflow.FakeParticipants.GrpcAnswer;
import io.grpc.Status;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.failure.ApplicationFailure;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;
import org.springframework.beans.factory.annotation.Autowired;

/** Cevabı gelmeyen çağrılar (SPEC 4.3): işin yapılıp yapılmadığı bilinmez. */
class UncertainPaymentIT extends WorkflowScenario {

  private static final GrpcAnswer<?> NO_ANSWER = losesTheAnswer();
  private static final GrpcAnswer<?> UNAVAILABLE =
      fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE");
  private static final GrpcAnswer<?> INVALID_REQUEST =
      fails(Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST");

  @Autowired PaymentActivities activities;

  @Test
  void ac13_holdIsRequestedAgainWhenItsAnswerIsLost() {
    PARTICIPANTS.answerFirst(HOLD, losesTheAnswer());

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, HOLD, PAYMENT, CAPTURE);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac14_ac63_acceptedPaymentIsNotSentAgain() {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac15_lostPaymentIsSentAgainWithTheSameId() {
    PARTICIPANTS.answerFirst(PAYMENT, NO_ANSWER);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, PAYMENT, CAPTURE);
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
    PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    assertStatus(id, "COMPLETED");
  }

  @Test
  void ac18_holdIsReleasedWhenTheOtherBankTurnsOutToHaveRejected() {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, storedRejection(PaymentRejection.FAST_REJECTED));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, RELEASE);
    assertStatus(id, "REJECTED");
  }

  /** Bu kodları kütüphane kendisi de üretir; hiçbiri ödemenin yapılmadığını kanıtlamaz. */
  @ParameterizedTest
  @EnumSource(value = Status.Code.class, mode = Mode.EXCLUDE, names = "OK")
  void ac19_ac67_errorThatDoesNotProveAnythingIsFollowedByAQuery(Status.Code code) {
    PARTICIPANTS.answer(PAYMENT, failsWithoutDetail(code));
    PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE);
  }

  /** Hata, Temporal'ın yeniden denemesi demektir; dönen değer ise havalenin sonucunu belirler. */
  @Test
  void onlyAClearDecisionResolvesThePayment() {
    var id = runToCompletion();

    for (var answer :
        List.of(
            UNAVAILABLE,
            NO_ANSWER,
            failsWithoutDetail(Status.Code.INTERNAL),
            failsWithoutDetail(Status.Code.NOT_FOUND),
            storedRejection(PaymentRejection.PAYMENT_REJECTION_UNSPECIFIED),
            INVALID_REQUEST)) {
      PARTICIPANTS.answer(QUERY, answer);
      assertUnresolved(id);
    }

    PARTICIPANTS.answer(QUERY, PAYMENT_NOT_FOUND);
    for (var answer :
        List.of(
            UNAVAILABLE,
            NO_ANSWER,
            failsWithoutDetail(Status.Code.FAILED_PRECONDITION),
            INVALID_REQUEST,
            fails(Status.Code.FAILED_PRECONDITION, "IDEMPOTENCY_CONFLICT"))) {
      PARTICIPANTS.answer(PAYMENT, answer);
      assertUnresolved(id);
    }

    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.RECEIVER_ACCOUNT_CLOSED));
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
