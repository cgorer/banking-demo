package com.bank.transfer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Adım sırası ve kararlar; Temporal'ın bellek içi test sunucusuyla, HTTP ve veritabanı olmadan. */
class TransferWorkflowTest {

  private static final List<String> HAPPY_PATH =
      List.of(
          "checkFraud",
          "placeHold",
          "sendPayment",
          "captureHold",
          "complete",
          "notifyCustomer",
          "markNotified");

  private final TestWorkflowEnvironment temporal = TestWorkflowEnvironment.newInstance();
  private final FakeActivities activities = new FakeActivities();

  @BeforeEach
  void startWorker() {
    var worker = temporal.newWorker(TransferWorkflow.TASK_QUEUE);
    worker.registerWorkflowImplementationTypes(TransferWorkflowImpl.class);
    worker.registerActivitiesImplementations(activities);
    temporal.start();
  }

  @AfterEach
  void stopTemporal() {
    temporal.close();
  }

  @Test
  void stepsRunInOrder() {
    runTransfer();

    assertThat(activities.calls).isEqualTo(HAPPY_PATH);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"checkFraud", "placeHold", "sendPayment", "captureHold", "notifyCustomer"})
  void rejectedStepLeavesTheTransferForReview(String step) {
    activities.rejectedStep = step;

    assertStoppedAt(step);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"checkFraud", "placeHold", "sendPayment", "captureHold", "notifyCustomer"})
  void failedStepIsNotRepeatedAndLeavesTheTransferForReview(String step) {
    activities.failedStep = step;

    assertStoppedAt(step);
  }

  private void assertStoppedAt(String step) {
    assertThatThrownBy(this::runTransfer).isInstanceOf(WorkflowFailedException.class);

    var expected = new ArrayList<>(HAPPY_PATH.subList(0, HAPPY_PATH.indexOf(step) + 1));
    expected.add("requireAttention");
    assertThat(activities.calls).isEqualTo(expected);
  }

  private void runTransfer() {
    temporal
        .getWorkflowClient()
        .newWorkflowStub(
            TransferWorkflow.class,
            WorkflowOptions.newBuilder()
                .setTaskQueue(TransferWorkflow.TASK_QUEUE)
                .setWorkflowRunTimeout(Duration.ofHours(1))
                .build())
        .run(UUID.randomUUID());
  }

  private static final class FakeActivities
      implements ParticipantActivities, PaymentActivities, TransferRecordActivities {

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private volatile String rejectedStep;
    private volatile String failedStep;

    @Override
    public StepResult checkFraud(UUID transferId) {
      return answer("checkFraud");
    }

    @Override
    public StepResult placeHold(UUID transferId) {
      return answer("placeHold");
    }

    @Override
    public StepResult sendPayment(UUID transferId) {
      return answer("sendPayment");
    }

    @Override
    public StepResult captureHold(UUID transferId) {
      return answer("captureHold");
    }

    @Override
    public StepResult notifyCustomer(UUID transferId) {
      return answer("notifyCustomer");
    }

    @Override
    public void complete(UUID transferId) {
      calls.add("complete");
    }

    @Override
    public void markNotified(UUID transferId) {
      calls.add("markNotified");
    }

    @Override
    public void requireAttention(UUID transferId) {
      calls.add("requireAttention");
    }

    private StepResult answer(String step) {
      calls.add(step);
      if (step.equals(failedStep)) {
        throw ApplicationFailure.newFailure("cevap yok", "UNKNOWN");
      }
      return new StepResult(step.equals(rejectedStep) ? "CODE" : null);
    }
  }
}
