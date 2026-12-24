package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.ORDER;
import static com.bank.transfer.workflow.FakeParticipants.ORDER_QUERY;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.STORED_ACCEPTANCE;
import static com.bank.transfer.workflow.FakeParticipants.STORED_EXECUTION;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.losesTheAnswer;
import static com.bank.transfer.workflow.FakeParticipants.rejects;

import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.stock.v1.OrderRejection;
import io.grpc.Status;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Test değil, araçtır: {@link WorkflowReplayTest}'in kullandığı geçmişleri gerçek Temporal'dan
 * kaydeder. Yalnızca {@code -Dhistories.version=v2} gibi bir sürüm verilince çalışır ve var olan
 * dosyanın üzerine yazmaz ({@code histories/README.md}).
 */
@EnabledIfSystemProperty(named = "histories.version", matches = "v\\d+")
class HistoryRecorderIT extends WorkflowScenario {

  @Test
  void transferCompleted() throws IOException {
    recordTransfer("completed");
  }

  @Test
  void transferRejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.FAST_REJECTED));

    recordTransfer("rejected");
  }

  @Test
  void transferPaymentRetried() throws IOException {
    PARTICIPANTS.answerFirst(PAYMENT, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));

    recordTransfer("payment-retried");
  }

  @Test
  void transferUncertainAccepted() throws IOException {
    PARTICIPANTS.answer(PAYMENT, losesTheAnswer());
    PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);

    recordTransfer("uncertain-accepted");
  }

  @Test
  void transferUncertainRejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.FAST_REJECTED));
    PARTICIPANTS.answerFirst(PAYMENT, losesTheAnswer());

    recordTransfer("uncertain-rejected");
  }

  @Test
  void orderCompleted() throws IOException {
    recordOrder("completed");
  }

  @Test
  void orderRejected() throws IOException {
    PARTICIPANTS.answer(ORDER, rejects(OrderRejection.STOCK_REJECTED));

    recordOrder("rejected");
  }

  @Test
  void orderRetried() throws IOException {
    PARTICIPANTS.answerFirst(ORDER, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));

    recordOrder("order-retried");
  }

  @Test
  void orderUncertainExecuted() throws IOException {
    PARTICIPANTS.answer(ORDER, losesTheAnswer());
    PARTICIPANTS.answer(ORDER_QUERY, STORED_EXECUTION);

    recordOrder("uncertain-executed");
  }

  @Test
  void orderUncertainRejected() throws IOException {
    PARTICIPANTS.answer(ORDER, rejects(OrderRejection.STOCK_REJECTED));
    PARTICIPANTS.answerFirst(ORDER, losesTheAnswer());

    recordOrder("uncertain-rejected");
  }

  private void recordTransfer(String name) throws IOException {
    save(TransferWorkflow.idFor(startTransfer()), "", name);
  }

  private void recordOrder(String name) throws IOException {
    save(StockOrderWorkflow.idFor(startStockOrder()), "stock-order", name);
  }

  private void save(String workflowId, String directory, String name) throws IOException {
    awaitWorkflow(workflowId, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    var history =
        temporal
            .fetchHistory(workflowId)
            .toJson(true)
            // Süreç numarası ve bilgisayar adı depoya girmesin.
            .replaceAll("\\d+@[\\w.-]+", "1@recorder");
    var file = "%s-%s.json".formatted(System.getProperty("histories.version"), name);
    Files.writeString(
        Path.of("src/test/resources/histories", directory, file),
        history + "\n",
        StandardOpenOption.CREATE_NEW);
  }
}
