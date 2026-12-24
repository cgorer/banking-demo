package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.ORDER;
import static org.assertj.core.api.Assertions.assertThat;

import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** Hisse alımının hatasız yolu (SPEC-hisse 4.2). */
class StockOrderHappyPathIT extends WorkflowScenario {

  private static final String SENDER = "TR060006200000000000001001";

  @Test
  void orderGoesThroughTheThreeStepsInOrder() {
    var id = runToCompletion();

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(HOLD, ORDER, CAPTURE);
    var order = transfers.getStockOrder(id.toString());
    assertThat(order.json("/status")).isEqualTo("COMPLETED");
    assertThat(order.json("/attentionRequired")).isEqualTo("false");
    assertThat(eventsOf(id)).containsExactly("COMPLETED");
  }

  /** Hesaptan emrin toplamı bloke edilir; hisse servisi adedi ve birim fiyatı alır. */
  @Test
  void participantsReceiveTheOrder() {
    var id = runToCompletion();

    assertThat(PARTICIPANTS.requestOf(id, HOLD))
        .contains("iban: \"" + SENDER + "\"", "amount: \"370.35\"");
    assertThat(PARTICIPANTS.requestOf(id, ORDER))
        .contains(
            "sender_iban: \"" + SENDER + "\"",
            "symbol: \"THYAO\"",
            "quantity: 3",
            "price: \"123.45\"");
  }

  @Test
  void orderIsNotCompletedBeforeTheLastStepSucceeds() {
    var statusDuringCall = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call ->
        statusDuringCall.add(
            transfers.getStockOrder(call.transferId().toString()).json("/status")));

    runToCompletion();

    assertThat(statusDuringCall).containsExactly("PENDING", "PENDING", "PENDING");
  }

  /** Temporal arayüzünü açan herkes geçmişi görür. */
  @Test
  void ac41_historyOfACompletedOrderHasNoCustomerData() {
    var id = runToCompletion();

    assertThat(temporal.fetchHistory("stock-order-" + id).getEvents().toString())
        .contains(id.toString())
        .doesNotContain(SENDER, "THYAO", "123.45", "370.35");
  }

  private UUID runToCompletion() {
    var response =
        transfers.createStockOrder(UUID.randomUUID().toString(), SENDER, "THYAO", 3, "123.45");
    assertThat(response.status()).isEqualTo(202);
    var id = UUID.fromString(response.json("/orderId"));
    awaitWorkflow("stock-order-" + id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    return id;
  }
}
