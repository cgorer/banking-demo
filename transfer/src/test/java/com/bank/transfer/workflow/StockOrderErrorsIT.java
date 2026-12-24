package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.ORDER;
import static com.bank.transfer.workflow.FakeParticipants.ORDER_QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.STORED_EXECUTION;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.losesTheAnswer;
import static com.bank.transfer.workflow.FakeParticipants.rejects;
import static com.bank.transfer.workflow.FakeParticipants.storedRejection;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.bank.account.v1.PlaceHoldResponse;
import com.bank.stock.v1.OrderRejection;
import io.grpc.Status;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.failure.ApplicationFailure;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Hisse alımında hatalar, gerçek ağ ve gerçek Temporal ile. Bütün ret kodları ve uzun kesintiler
 * {@link StockOrderWorkflowTest} içindedir.
 */
class StockOrderErrorsIT extends WorkflowScenario {

  @Autowired StockOrderActivities activities;

  @Test
  void ac49_executedOrderIsNotPlacedAgainWhenItsAnswerIsLost() {
    PARTICIPANTS.answer(ORDER, losesTheAnswer());
    PARTICIPANTS.answer(ORDER_QUERY, STORED_EXECUTION);

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER, ORDER_QUERY, CAPTURE);
    assertEnded(id, "COMPLETED", null);
  }

  /** Aynı kimlik, ilk istek geç ulaşsa bile hisse servisinde ikinci bir emir yaratmaz. */
  @Test
  void ac49_orderThatNeverArrivedIsPlacedAgainWithTheSameId() {
    PARTICIPANTS.answerFirst(ORDER, losesTheAnswer());

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER, ORDER_QUERY, ORDER, CAPTURE);
    assertEnded(id, "COMPLETED", null);
  }

  @Test
  void ac49_ac50_holdIsReleasedWhenTheOrderTurnsOutToBeRejected() {
    PARTICIPANTS.answer(ORDER, losesTheAnswer());
    PARTICIPANTS.answer(ORDER_QUERY, storedRejection(OrderRejection.STOCK_REJECTED));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER, ORDER_QUERY, RELEASE);
    assertEnded(id, "REJECTED", "STOCK_REJECTED");
  }

  /** Kesin cevap yokken bloke yerinde kalır; servis düzelince emir kendiliğinden biter. */
  @Test
  void ac42_holdStaysWhileTheOrderIsUncertain() {
    PARTICIPANTS.answer(ORDER, losesTheAnswer());
    PARTICIPANTS.answer(ORDER_QUERY, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));

    var id = startStockOrder();
    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> PARTICIPANTS.callsFor(id).stream().filter(ORDER_QUERY::equals).count() >= 3);

    assertThat(PARTICIPANTS.callsFor(id)).doesNotContain(RELEASE, CAPTURE);
    assertPending(id, false);
    PARTICIPANTS.answer(ORDER_QUERY, STORED_EXECUTION);
    awaitOrder(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    assertEnded(id, "COMPLETED", null);
  }

  @Test
  void ac50_holdIsReleasedBeforeTheCustomerSeesTheRejection() {
    PARTICIPANTS.answer(ORDER, rejects(OrderRejection.STOCK_REJECTED));
    var statusDuringRelease = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      if (call.operation().equals(RELEASE)) {
        var order = transfers.getStockOrder(call.transferId().toString());
        statusDuringRelease.add(order.json("/status"));
      }
    });

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER, RELEASE);
    assertThat(statusDuringRelease).containsExactly("PENDING");
    assertEnded(id, "REJECTED", "STOCK_REJECTED");
  }

  @Test
  void insufficientFundsEndTheOrderBeforeItIsPlaced() {
    PARTICIPANTS.answer(HOLD, rejects(PlaceHoldResponse.Rejection.INSUFFICIENT_FUNDS));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD);
    assertEnded(id, "REJECTED", "INSUFFICIENT_FUNDS");
  }

  @Test
  void holdIsReleasedWhenTheAccountServiceStaysUnavailable() {
    PARTICIPANTS.answer(HOLD, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));

    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, HOLD, HOLD, HOLD, RELEASE);
    assertEnded(id, "FAILED", "ACCOUNT_UNAVAILABLE");
  }

  @Test
  void unexpectedAnswerIsLeftForReviewWithTheHoldInPlace() {
    PARTICIPANTS.answer(ORDER, fails(Status.Code.FAILED_PRECONDITION, "IDEMPOTENCY_CONFLICT"));

    var id = startStockOrder();
    awaitOrder(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED);

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER);
    assertPending(id, true);
  }

  /** Hata, Temporal'ın yeniden denemesi demektir; dönen değer ise emrin sonucunu belirler. */
  @Test
  void onlyAClearDecisionResolvesTheOrder() {
    var id = runToCompletion();

    for (var answer :
        List.of(
            losesTheAnswer(),
            fails(Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST"),
            fails(Status.Code.FAILED_PRECONDITION, "IDEMPOTENCY_CONFLICT"))) {
      PARTICIPANTS.answer(ORDER, answer); // Sorgu "kayıtlı değil" der, emir yeniden gönderilir.
      assertThatThrownBy(() -> activities.resolveOrder(id)).isInstanceOf(ApplicationFailure.class);
    }

    PARTICIPANTS.answer(ORDER, rejects(OrderRejection.STOCK_REJECTED));
    assertThat(activities.resolveOrder(id)).isEqualTo(new StepResult(422, "STOCK_REJECTED"));
  }

  private UUID runToCompletion() {
    var id = startStockOrder();
    awaitOrder(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }

  private void awaitOrder(UUID id, WorkflowExecutionStatus status) {
    awaitWorkflow(StockOrderWorkflow.idFor(id), status);
  }

  private void assertPending(UUID id, boolean attention) {
    var order = transfers.getStockOrder(id.toString());
    assertThat(order.json("/status")).isEqualTo("PENDING");
    assertThat(order.json("/attentionRequired")).isEqualTo(String.valueOf(attention));
    assertThat(eventsOf(id)).isEmpty();
  }

  private void assertEnded(UUID id, String status, String failureCode) {
    var order = transfers.getStockOrder(id.toString());
    assertThat(order.json("/status")).isEqualTo(status);
    assertThat(order.json("/attentionRequired")).isEqualTo("false");
    if (failureCode == null) {
      assertThat(eventsOf(id)).containsExactly(status);
    } else {
      assertThat(order.json("/failureCode")).isEqualTo(failureCode);
      assertThat(eventsOf(id)).containsExactly(status + " " + failureCode);
    }
  }
}
