package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.STORED_ACCEPTANCE;
import static com.bank.transfer.workflow.FakeParticipants.fails;
import static com.bank.transfer.workflow.FakeParticipants.losesTheAnswer;
import static com.bank.transfer.workflow.FakeParticipants.rejects;

import com.bank.fastgateway.v1.PaymentRejection;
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
  void completed() throws IOException {
    record("completed");
  }

  @Test
  void rejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.FAST_REJECTED));

    record("rejected");
  }

  @Test
  void paymentRetried() throws IOException {
    PARTICIPANTS.answerFirst(PAYMENT, fails(Status.Code.UNAVAILABLE, "TEMPORARILY_UNAVAILABLE"));

    record("payment-retried");
  }

  @Test
  void uncertainAccepted() throws IOException {
    PARTICIPANTS.answer(PAYMENT, losesTheAnswer());
    PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);

    record("uncertain-accepted");
  }

  @Test
  void uncertainRejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, rejects(PaymentRejection.FAST_REJECTED));
    PARTICIPANTS.answerFirst(PAYMENT, losesTheAnswer());

    record("uncertain-rejected");
  }

  private void record(String name) throws IOException {
    var id = startTransfer();
    awaitWorkflow(id, WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
    var history =
        temporal
            .fetchHistory(TransferWorkflow.idFor(id))
            .toJson(true)
            // Süreç numarası ve bilgisayar adı depoya girmesin.
            .replaceAll("\\d+@[\\w.-]+", "1@recorder");
    var file = "%s-%s.json".formatted(System.getProperty("histories.version"), name);
    Files.writeString(
        Path.of("src/test/resources/histories", file),
        history + "\n",
        StandardOpenOption.CREATE_NEW);
  }
}
