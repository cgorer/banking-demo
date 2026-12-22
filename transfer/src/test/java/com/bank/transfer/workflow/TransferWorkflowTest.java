package com.bank.transfer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transfer.domain.FailureCode;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
  void failedStepIsNotRepeatedAndLeavesTheTransferForReview(String step) {
    activities.failedStep = step;

    assertStoppedAt(step);
  }

  @ParameterizedTest
  @CsvSource({
    // İş reddi: geri alınacak bloke yalnızca FAST adımında vardır.
    "checkFraud,    422, FRAUD_LIMIT_EXCEEDED,    reject FRAUD_LIMIT_EXCEEDED",
    "checkFraud,    422, FRAUD_BLACKLISTED,       reject FRAUD_BLACKLISTED",
    "placeHold,     422, INSUFFICIENT_FUNDS,      reject INSUFFICIENT_FUNDS",
    "placeHold,     422, ACCOUNT_NOT_FOUND,       reject ACCOUNT_NOT_FOUND",
    "sendPayment,   422, RECEIVER_ACCOUNT_CLOSED, releaseHold; reject RECEIVER_ACCOUNT_CLOSED",
    "sendPayment,   422, FAST_REJECTED,           releaseHold; reject FAST_REJECTED",
    // Beklenmeyen 4xx: bizim hatamız.
    "checkFraud,    400, INVALID_REQUEST,         fail INTERNAL_ERROR",
    "checkFraud,    409, IDEMPOTENCY_CONFLICT,    fail INTERNAL_ERROR",
    "checkFraud,    422, INSUFFICIENT_FUNDS,      fail INTERNAL_ERROR",
    "placeHold,     400, INVALID_REQUEST,         releaseHold; fail INTERNAL_ERROR",
    "placeHold,     404, HTTP_404,                releaseHold; fail INTERNAL_ERROR",
    "placeHold,     422, HTTP_422,                releaseHold; fail INTERNAL_ERROR",
  })
  void rejectedStepEndsTheTransferAndNotifiesTheCustomer(
      String step, int status, String code, String ending) {
    activities.results.put(step, new StepResult(status, code));

    runTransfer();

    assertThat(activities.calls)
        .isEqualTo(callsUntil(step, ending + "; notifyCustomer; markNotified"));
  }

  /** Müşteri PENDING görmeye devam eder; bloke kalkmaz, sonraki adıma geçilmez. */
  @ParameterizedTest
  @CsvSource({
    "placeHold,      409, IDEMPOTENCY_CONFLICT",
    "placeHold,      409, HTTP_409",
    "sendPayment,    400, INVALID_REQUEST",
    "sendPayment,    409, IDEMPOTENCY_CONFLICT",
    "sendPayment,    422, HTTP_422",
    "sendPayment,    422, INSUFFICIENT_FUNDS",
    "sendPayment,    400, FAST_REJECTED",
    "captureHold,    409, HOLD_ALREADY_RELEASED",
    "notifyCustomer, 409, IDEMPOTENCY_CONFLICT",
  })
  void rejectionThatCannotBeTrustedIsLeftForReview(String step, int status, String code) {
    activities.results.put(step, new StepResult(status, code));

    assertStoppedAt(step);
  }

  @Test
  void transferIsNotRejectedWhileItsHoldRemains() {
    activities.results.put("sendPayment", new StepResult(422, "FAST_REJECTED"));
    activities.results.put("releaseHold", new StepResult(409, "HOLD_ALREADY_CAPTURED"));

    assertThatThrownBy(this::runTransfer).isInstanceOf(WorkflowFailedException.class);

    assertThat(activities.calls)
        .isEqualTo(callsUntil("sendPayment", "releaseHold; requireAttention"));
  }

  private void assertStoppedAt(String step) {
    assertThatThrownBy(this::runTransfer).isInstanceOf(WorkflowFailedException.class);

    assertThat(activities.calls).isEqualTo(callsUntil(step, "requireAttention"));
  }

  /** Mutlu yolun {@code step} dahil başı ve ardından gelen çağrılar. */
  private static List<String> callsUntil(String step, String then) {
    var calls = new ArrayList<>(HAPPY_PATH.subList(0, HAPPY_PATH.indexOf(step) + 1));
    calls.addAll(List.of(then.split("; ")));
    return calls;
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
    private final Map<String, StepResult> results = new ConcurrentHashMap<>();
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
    public StepResult releaseHold(UUID transferId) {
      return answer("releaseHold");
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
    public void reject(UUID transferId, FailureCode failureCode) {
      calls.add("reject " + failureCode);
    }

    @Override
    public void fail(UUID transferId, FailureCode failureCode) {
      calls.add("fail " + failureCode);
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
      return results.getOrDefault(step, StepResult.success());
    }
  }
}
