package com.bank.transfer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transfer.domain.FailureCode;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.common.interceptors.WorkerInterceptorBase;
import io.temporal.common.interceptors.WorkflowInboundCallsInterceptor;
import io.temporal.common.interceptors.WorkflowInboundCallsInterceptorBase;
import io.temporal.common.interceptors.WorkflowOutboundCallsInterceptor;
import io.temporal.common.interceptors.WorkflowOutboundCallsInterceptorBase;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.WorkerFactoryOptions;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Adım sırası ve kararlar; Temporal'ın bellek içi test sunucusuyla, HTTP ve veritabanı olmadan. */
class TransferWorkflowTest {

  private static final String TIMEOUT = "TIMEOUT";
  private static final List<String> HAPPY_PATH =
      List.of("checkFraud", "placeHold", "sendPayment", "captureHold", "complete");

  private final TestWorkflowEnvironment temporal =
      TestWorkflowEnvironment.newInstance(
          TestEnvironmentOptions.newBuilder()
              .setWorkerFactoryOptions(
                  WorkerFactoryOptions.newBuilder().setWorkerInterceptors(new OldCode()).build())
              .build());
  private final FakeActivities activities = new FakeActivities();
  private volatile boolean startedByOldCode;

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
  @CsvSource({
    "checkFraud,  NOT_PROCESSED, 1;2;4,    fail FRAUD_UNAVAILABLE",
    "checkFraud,  UNKNOWN,       1;2;4,    fail FRAUD_UNAVAILABLE",
    "placeHold,   NOT_PROCESSED, 1;2;4,    releaseHold; fail ACCOUNT_UNAVAILABLE",
    "placeHold,   UNKNOWN,       1;2;4,    releaseHold; fail ACCOUNT_UNAVAILABLE",
    "sendPayment, NOT_PROCESSED, 2;4;8;16, releaseHold; fail FAST_UNAVAILABLE",
  })
  void ac09_ac10_ac11_ac12_stepIsRepeatedWithGrowingWaitsThenGivenUp(
      String step, String failure, String waits, String ending) {
    activities.failures.put(step, failures(failure, 100));

    runTransfer();

    assertWaits(step, waits);
    assertThat(activities.calls.stream().filter(call -> !call.equals(step)))
        .containsExactlyElementsOf(
            callsUntil(step, ending).stream().filter(call -> !call.equals(step)).toList());
  }

  @ParameterizedTest
  @CsvSource({"checkFraud, 3, 1;2;4", "placeHold, 3, 1;2;4", "sendPayment, 4, 2;4;8;16"})
  void ac08_transferContinuesWhenTheLastAttemptSucceeds(String step, int failed, String waits) {
    activities.failures.put(step, failures("NOT_PROCESSED", failed));

    runTransfer();

    assertWaits(step, waits);
    assertThat(activities.calls.stream().distinct().toList()).isEqualTo(HAPPY_PATH);
  }

  /**
   * Gönderim sonuçlarının bütün sıralamaları. Belirsizlik varsa release'e yalnızca karşı bankanın
   * kesin reddi götürür ve ödeme, sonucu sorulmadan yeniden gönderilmez.
   */
  @ParameterizedTest
  @CsvSource({"UNKNOWN, true", "UNKNOWN, false", "TIMEOUT, true", "TIMEOUT, false"})
  void ac42_holdIsNeverReleasedWhileThePaymentIsUncertain(String uncertainty, boolean accepted) {
    for (var notProcessed = 0; notProcessed < 5; notProcessed++) {
      for (var unanswered : List.of(0, 3)) {
        activities.reset();
        var sends = failures("NOT_PROCESSED", notProcessed);
        sends.add(uncertainty);
        activities.failures.put("sendPayment", sends);
        activities.failures.put("resolvePayment", failures("UNKNOWN", unanswered));
        if (!accepted) {
          activities.results.put("resolvePayment", new StepResult(422, "FAST_REJECTED"));
        }

        runTransfer();

        var expected = new ArrayList<>(List.of("checkFraud", "placeHold"));
        expected.addAll(Collections.nCopies(notProcessed + 1, "sendPayment"));
        expected.addAll(Collections.nCopies(unanswered + 1, "resolvePayment"));
        expected.addAll(
            accepted
                ? List.of("captureHold", "complete")
                : List.of("releaseHold", "reject FAST_REJECTED"));
        assertThat(activities.calls)
            .as("%d işlenmedi, %d cevapsız", notProcessed, unanswered)
            .isEqualTo(expected);
      }
    }
  }

  /**
   * Para gitmiş ya da gitmiş olabilir; vazgeçilmez. 10. başarısız denemede bir kez uyarılır, servis
   * düzelince havale kendiliğinden biter.
   */
  @ParameterizedTest
  @CsvSource({
    "resolvePayment, 9,  2;4;8;16;32;64;128;256;300",
    "resolvePayment, 12, 2;4;8;16;32;64;128;256;300;300;300;300",
    "captureHold,    9,  2;4;8;16;32;64;128;256;300",
    "captureHold,    12, 2;4;8;16;32;64;128;256;300;300;300;300",
    "releaseHold,    9,  2;4;8;16;32;64;128;256;300",
    "releaseHold,    12, 2;4;8;16;32;64;128;256;300;300;300;300",
  })
  void ac16_ac17_ac20_ac23_stepIsNeverGivenUpAndAlertsOnce(String step, int failed, String waits) {
    if (step.equals("resolvePayment")) {
      activities.failures.put("sendPayment", failures("UNKNOWN", 1));
    }
    if (step.equals("releaseHold")) {
      activities.results.put("sendPayment", new StepResult(422, "FAST_REJECTED"));
    }
    activities.failures.put(step, failures("NOT_PROCESSED", failed));

    runTransfer();

    assertWaits(step, waits);
    var expected = new ArrayList<>(List.of("checkFraud", "placeHold", "sendPayment"));
    expected.addAll(Collections.nCopies(Math.min(failed, 10), step));
    if (failed >= 10) {
      expected.add("requireAttention");
    }
    expected.addAll(Collections.nCopies(failed + 1 - Math.min(failed, 10), step));
    expected.addAll(
        switch (step) {
          case "resolvePayment" -> List.of("captureHold", "complete");
          case "captureHold" -> List.of("complete");
          default -> List.of("reject FAST_REJECTED");
        });
    assertThat(activities.calls).isEqualTo(expected);
  }

  /**
   * Sonucu eski kodla yazılmış havale eski yoldan biter; olayı henüz yazılmamış olabilir (SPEC
   * 18.3.6).
   */
  @ParameterizedTest
  @CsvSource({"200, , complete", "422, FAST_REJECTED, reject FAST_REJECTED"})
  void ac60_transferRecordedByTheOldCodeStillNotifies(int status, String code, String outcome) {
    startedByOldCode = true;
    if (code != null) {
      activities.results.put("sendPayment", new StepResult(status, code));
    }

    runTransfer();

    assertThat(activities.calls).endsWith(outcome, "notifyCustomer", "markNotified");
  }

  @Test
  void oldNotificationStepIsGivenUpAfterTenAttempts() {
    startedByOldCode = true;
    activities.failures.put("notifyCustomer", failures("NOT_PROCESSED", 100));

    runTransfer();

    assertWaits("notifyCustomer", "1;2;4;8;16;32;64;128;256");
    assertThat(activities.calls)
        .containsSubsequence("complete", "notifyCustomer", "markNotificationFailed")
        .doesNotContain("requireAttention", "markNotified");
  }

  @Test
  void oldNotificationStepIsGivenUpAtOnceWhenRejected() {
    startedByOldCode = true;
    activities.results.put("notifyCustomer", new StepResult(409, "IDEMPOTENCY_CONFLICT"));

    runTransfer();

    assertThat(activities.calls)
        .isEqualTo(callsUntil("complete", "notifyCustomer; markNotificationFailed"));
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
  void rejectedStepEndsTheTransfer(String step, int status, String code, String ending) {
    activities.results.put(step, new StepResult(status, code));

    runTransfer();

    assertThat(activities.calls).isEqualTo(callsUntil(step, ending));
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

  private static Queue<String> failures(String type, int count) {
    return new ArrayDeque<>(Collections.nCopies(count, type));
  }

  /** Test sunucusunun saati beklemeleri atlar ama süreyi doğru gösterir; rastgelelik yoktur. */
  private void assertWaits(String step, String expectedSeconds) {
    var startedAt = activities.startTimes.get(step);
    var waits = new ArrayList<Long>();
    for (var i = 1; i < startedAt.size(); i++) {
      waits.add(Math.round((startedAt.get(i) - startedAt.get(i - 1)) / 1000.0));
    }
    assertThat(waits.stream().map(String::valueOf).collect(Collectors.joining(";")))
        .isEqualTo(expectedSeconds);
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

  /**
   * Eski kod sonucu yazmış, sonra yerini yeni koda bırakmıştır. Temporal sonuca kadar geçmişi
   * oynatır ve en eski sürümü söyler; ondan sonra sorulan sürüm artık yenisidir.
   */
  private final class OldCode extends WorkerInterceptorBase {

    @Override
    public WorkflowInboundCallsInterceptor interceptWorkflow(WorkflowInboundCallsInterceptor next) {
      return new WorkflowInboundCallsInterceptorBase(next) {
        @Override
        public void init(WorkflowOutboundCallsInterceptor outbound) {
          super.init(
              new WorkflowOutboundCallsInterceptorBase(outbound) {
                @Override
                public int getVersion(String changeId, int minSupported, int maxSupported) {
                  return startedByOldCode && !activities.outcomeRecorded()
                      ? minSupported
                      : super.getVersion(changeId, minSupported, maxSupported);
                }
              });
        }
      };
    }
  }

  private final class FakeActivities
      implements ParticipantActivities, PaymentActivities, TransferRecordActivities {

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, StepResult> results = new ConcurrentHashMap<>();
    private final Map<String, Queue<String>> failures = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> startTimes = new ConcurrentHashMap<>();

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
    public StepResult resolvePayment(UUID transferId) {
      return answer("resolvePayment");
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
    public void markNotificationFailed(UUID transferId) {
      calls.add("markNotificationFailed");
    }

    @Override
    public void requireAttention(UUID transferId) {
      calls.add("requireAttention");
    }

    private boolean outcomeRecorded() {
      return calls.stream().anyMatch(call -> call.matches("complete|(reject|fail) .*"));
    }

    private void reset() {
      calls.clear();
      results.clear();
      failures.clear();
      startTimes.clear();
    }

    private StepResult answer(String step) {
      calls.add(step);
      startTimes
          .computeIfAbsent(step, key -> new CopyOnWriteArrayList<>())
          .add(temporal.currentTimeMillis());
      var failure = failures.getOrDefault(step, new ArrayDeque<>()).poll();
      if (TIMEOUT.equals(failure)) {
        temporal.sleep(Duration.ofSeconds(9)); // Activity'nin 8 sn'lik süresini aşar.
        return StepResult.success();
      }
      if (failure != null) {
        throw ApplicationFailure.newFailure("cevap yok", failure);
      }
      return results.getOrDefault(step, StepResult.success());
    }
  }
}
