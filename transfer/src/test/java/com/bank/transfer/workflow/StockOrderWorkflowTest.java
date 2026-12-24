package com.bank.transfer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transfer.domain.FailureCode;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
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

/**
 * Hisse emrinin hata kuralları havaleninkilerle aynıdır (SPEC-hisse 4.2). Temporal'ın bellek içi
 * test sunucusuyla, gRPC ve veritabanı olmadan.
 */
class StockOrderWorkflowTest {

  private static final String TIMEOUT = "TIMEOUT";
  private static final List<String> HAPPY_PATH =
      List.of("placeOrderHold", "placeOrder", "captureHold", "complete");

  private final TestWorkflowEnvironment temporal = TestWorkflowEnvironment.newInstance();
  private final FakeActivities activities = new FakeActivities();

  @BeforeEach
  void startWorker() {
    var worker = temporal.newWorker(TransferWorkflow.TASK_QUEUE);
    worker.registerWorkflowImplementationTypes(StockOrderWorkflowImpl.class);
    worker.registerActivitiesImplementations(activities);
    temporal.start();
  }

  @AfterEach
  void stopTemporal() {
    temporal.close();
  }

  @ParameterizedTest
  @CsvSource({
    "placeOrderHold, NOT_PROCESSED, 1;2;4,    releaseHold; fail ACCOUNT_UNAVAILABLE",
    "placeOrderHold, UNKNOWN,       1;2;4,    releaseHold; fail ACCOUNT_UNAVAILABLE",
    "placeOrder,     NOT_PROCESSED, 2;4;8;16, releaseHold; fail STOCK_UNAVAILABLE",
  })
  void stepIsRepeatedWithGrowingWaitsThenGivenUp(
      String step, String failure, String waits, String ending) {
    activities.failures.put(step, failures(failure, 100));

    runOrder();

    assertWaits(step, waits);
    assertThat(activities.calls.stream().distinct().toList()).isEqualTo(callsUntil(step, ending));
  }

  @ParameterizedTest
  @CsvSource({"placeOrderHold, 3, 1;2;4", "placeOrder, 4, 2;4;8;16"})
  void orderContinuesWhenTheLastAttemptSucceeds(String step, int failed, String waits) {
    activities.failures.put(step, failures("NOT_PROCESSED", failed));

    runOrder();

    assertWaits(step, waits);
    assertThat(activities.calls.stream().distinct().toList()).isEqualTo(HAPPY_PATH);
  }

  /**
   * Gönderim sonuçlarının bütün sıralamaları. Belirsizlik varsa emir sorulmadan yeniden
   * gönderilmez; release'e yalnızca hisse servisinin kesin reddi götürür (AC-42'nin karşılığı).
   */
  @ParameterizedTest
  @CsvSource({"UNKNOWN, true", "UNKNOWN, false", "TIMEOUT, true", "TIMEOUT, false"})
  void ac42_ac49_holdIsNeverReleasedWhileTheOrderIsUncertain(String uncertainty, boolean executed) {
    for (var notProcessed = 0; notProcessed < 5; notProcessed++) {
      for (var unanswered : List.of(0, 3)) {
        activities.reset();
        var sends = failures("NOT_PROCESSED", notProcessed);
        sends.add(uncertainty);
        activities.failures.put("placeOrder", sends);
        activities.failures.put("resolveOrder", failures("UNKNOWN", unanswered));
        if (!executed) {
          activities.results.put("resolveOrder", new StepResult(422, "STOCK_REJECTED"));
        }

        runOrder();

        var expected = new ArrayList<>(List.of("placeOrderHold"));
        expected.addAll(Collections.nCopies(notProcessed + 1, "placeOrder"));
        expected.addAll(Collections.nCopies(unanswered + 1, "resolveOrder"));
        expected.addAll(
            executed
                ? List.of("captureHold", "complete")
                : List.of("releaseHold", "reject STOCK_REJECTED"));
        assertThat(activities.calls)
            .as("%d işlenmedi, %d cevapsız", notProcessed, unanswered)
            .isEqualTo(expected);
      }
    }
  }

  /** 10. başarısız denemede bir kez uyarılır; servis düzelince emir kendiliğinden biter. */
  @ParameterizedTest
  @CsvSource({
    "resolveOrder, 9,  2;4;8;16;32;64;128;256;300",
    "resolveOrder, 12, 2;4;8;16;32;64;128;256;300;300;300;300",
    "captureHold,  9,  2;4;8;16;32;64;128;256;300",
    "captureHold,  12, 2;4;8;16;32;64;128;256;300;300;300;300",
    "releaseHold,  9,  2;4;8;16;32;64;128;256;300",
    "releaseHold,  12, 2;4;8;16;32;64;128;256;300;300;300;300",
  })
  void stepIsNeverGivenUpAndAlertsOnce(String step, int failed, String waits) {
    if (step.equals("resolveOrder")) {
      activities.failures.put("placeOrder", failures("UNKNOWN", 1));
    }
    if (step.equals("releaseHold")) {
      activities.results.put("placeOrder", new StepResult(422, "STOCK_REJECTED"));
    }
    activities.failures.put(step, failures("NOT_PROCESSED", failed));

    runOrder();

    assertWaits(step, waits);
    var expected = new ArrayList<>(List.of("placeOrderHold", "placeOrder"));
    expected.addAll(Collections.nCopies(Math.min(failed, 10), step));
    if (failed >= 10) {
      expected.add("requireAttention");
    }
    expected.addAll(Collections.nCopies(failed + 1 - Math.min(failed, 10), step));
    expected.addAll(
        switch (step) {
          case "resolveOrder" -> List.of("captureHold", "complete");
          case "captureHold" -> List.of("complete");
          default -> List.of("reject STOCK_REJECTED");
        });
    assertThat(activities.calls).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({
    "placeOrderHold, 422, INSUFFICIENT_FUNDS, reject INSUFFICIENT_FUNDS",
    "placeOrderHold, 422, ACCOUNT_NOT_FOUND,  reject ACCOUNT_NOT_FOUND",
    "placeOrder,     422, STOCK_REJECTED,     releaseHold; reject STOCK_REJECTED",
    // Beklenmeyen 4xx: bizim hatamız.
    "placeOrderHold, 400, INVALID_REQUEST,    releaseHold; fail INTERNAL_ERROR",
    "placeOrderHold, 422, STOCK_REJECTED,     releaseHold; fail INTERNAL_ERROR",
  })
  void ac50_rejectedStepEndsTheOrder(String step, int status, String code, String ending) {
    activities.results.put(step, new StepResult(status, code));

    runOrder();

    assertThat(activities.calls).isEqualTo(callsUntil(step, ending));
  }

  /** Müşteri PENDING görmeye devam eder; bloke kalkmaz, sonraki adıma geçilmez. */
  @ParameterizedTest
  @CsvSource({
    "placeOrderHold, 409, IDEMPOTENCY_CONFLICT",
    "placeOrder,     400, INVALID_REQUEST",
    "placeOrder,     409, IDEMPOTENCY_CONFLICT",
    "placeOrder,     422, FAST_REJECTED",
    "placeOrder,     400, STOCK_REJECTED",
    "captureHold,    409, HOLD_ALREADY_RELEASED",
  })
  void rejectionThatCannotBeTrustedIsLeftForReview(String step, int status, String code) {
    activities.results.put(step, new StepResult(status, code));

    assertThatThrownBy(this::runOrder).isInstanceOf(WorkflowFailedException.class);

    assertThat(activities.calls).isEqualTo(callsUntil(step, "requireAttention"));
  }

  @Test
  void orderIsNotRejectedWhileItsHoldRemains() {
    activities.results.put("placeOrder", new StepResult(422, "STOCK_REJECTED"));
    activities.results.put("releaseHold", new StepResult(409, "HOLD_ALREADY_CAPTURED"));

    assertThatThrownBy(this::runOrder).isInstanceOf(WorkflowFailedException.class);

    assertThat(activities.calls)
        .isEqualTo(callsUntil("placeOrder", "releaseHold; requireAttention"));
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

  /** Mutlu yolun {@code step} dahil başı ve ardından gelen çağrılar. */
  private static List<String> callsUntil(String step, String then) {
    var calls = new ArrayList<>(HAPPY_PATH.subList(0, HAPPY_PATH.indexOf(step) + 1));
    calls.addAll(List.of(then.split("; ")));
    return calls;
  }

  private void runOrder() {
    temporal
        .getWorkflowClient()
        .newWorkflowStub(
            StockOrderWorkflow.class,
            WorkflowOptions.newBuilder()
                .setTaskQueue(TransferWorkflow.TASK_QUEUE)
                .setWorkflowRunTimeout(Duration.ofHours(1))
                .build())
        .run(UUID.randomUUID());
  }

  private final class FakeActivities
      implements ParticipantActivities, StockOrderActivities, StockOrderRecordActivities {

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, StepResult> results = new ConcurrentHashMap<>();
    private final Map<String, Queue<String>> failures = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> startTimes = new ConcurrentHashMap<>();

    @Override
    public StepResult placeOrderHold(UUID orderId) {
      return answer("placeOrderHold");
    }

    @Override
    public StepResult placeOrder(UUID orderId) {
      return answer("placeOrder");
    }

    @Override
    public StepResult resolveOrder(UUID orderId) {
      return answer("resolveOrder");
    }

    @Override
    public StepResult captureHold(UUID orderId) {
      return answer("captureHold");
    }

    @Override
    public StepResult releaseHold(UUID orderId) {
      return answer("releaseHold");
    }

    // Yalnızca havalenin adımları; çağrılırlarsa beklenen listelerin hiçbirine uymazlar.

    @Override
    public StepResult checkFraud(UUID transferId) {
      return answer("checkFraud");
    }

    @Override
    public StepResult placeHold(UUID transferId) {
      return answer("placeHold");
    }

    @Override
    public StepResult notifyCustomer(UUID transferId) {
      return answer("notifyCustomer");
    }

    @Override
    public void complete(UUID orderId) {
      calls.add("complete");
    }

    @Override
    public void reject(UUID orderId, FailureCode failureCode) {
      calls.add("reject " + failureCode);
    }

    @Override
    public void fail(UUID orderId, FailureCode failureCode) {
      calls.add("fail " + failureCode);
    }

    @Override
    public void requireAttention(UUID orderId) {
      calls.add("requireAttention");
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
