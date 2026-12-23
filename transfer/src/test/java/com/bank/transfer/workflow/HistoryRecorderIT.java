package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.bank.transfer.workflow.FakeParticipants.success;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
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

  private static final ResponseDefinitionBuilder NO_ANSWER =
      aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER);

  @Test
  void completed() throws IOException {
    record("completed");
  }

  @Test
  void rejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, problem(422, "FAST_REJECTED"));

    record("rejected");
  }

  @Test
  void paymentRetried() throws IOException {
    PARTICIPANTS.answerFirst(PAYMENT, problem(503, "TEMPORARILY_UNAVAILABLE"));

    record("payment-retried");
  }

  @Test
  void uncertainAccepted() throws IOException {
    PARTICIPANTS.answer(PAYMENT, NO_ANSWER);
    PARTICIPANTS.answer(QUERY, success("status", "ACCEPTED"));

    record("uncertain-accepted");
  }

  @Test
  void uncertainRejected() throws IOException {
    PARTICIPANTS.answer(PAYMENT, problem(422, "FAST_REJECTED"));
    PARTICIPANTS.answerFirst(PAYMENT, NO_ANSWER);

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
