package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.bank.transfer.workflow.FakeParticipants.success;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Paketlenmiş uygulama, uzak çağrıların cevabını ya da veritabanını beklerken {@code SIGKILL} ile
 * öldürülür ve yeniden açılır (SPEC-temporal 3.7). Her havale başka bir adımda yakalanır; hepsi
 * aynı çökmeyi yaşar.
 */
class CrashRecoveryIT {

  private static final TransferProcesses TRANSFER = new TransferProcesses();
  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();

  private static final CountDownLatch REACHED_THE_CRASH =
      new CountDownLatch(InterruptedTransfer.values().length);
  private static final CountDownLatch CRASHED = new CountDownLatch(1);
  private static final Map<UUID, Long> RESUMED_AT = new ConcurrentHashMap<>();

  private static long restartedAt;
  private static volatile Connection outcomeBlocker;

  /** Çökme anında cevabı beklenen çağrı ve havalenin bütün çağrıları, çökmeden öncekiler dahil. */
  private enum InterruptedTransfer {
    AC35_FRAUD(FRAUD_CHECK, FRAUD_CHECK, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE),
    AC35_HOLD(HOLD, FRAUD_CHECK, HOLD, HOLD, PAYMENT, CAPTURE),
    AC33_ACCEPTED_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE),
    AC34_LOST_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, PAYMENT, CAPTURE),
    AC35_CAPTURE(CAPTURE, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, CAPTURE),
    /** Capture cevabını alır, sonucu yazarken ölür. */
    AC35_OUTCOME(CAPTURE, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE),
    AC35_RELEASE(RELEASE, FRAUD_CHECK, HOLD, PAYMENT, RELEASE, RELEASE);

    private final UUID id = UUID.randomUUID();
    private final String interruptedCall;
    private final List<String> calls;

    InterruptedTransfer(String interruptedCall, String... calls) {
      this.interruptedCall = interruptedCall;
      this.calls = List.of(calls);
    }

    private String only(String operation) {
      return operation.replace("{transferId}", id.toString());
    }
  }

  @BeforeAll
  static void crashAndRestart() throws Exception {
    // Bekletilen cevaplar, bütün havaleler yakalanana kadar zaman aşımına uğramasın.
    TRANSFER.startInfrastructure(
        PARTICIPANTS,
        "--participants.account.response-timeout=30s",
        "--participants.fraud.response-timeout=30s",
        "--participants.fast-gateway.response-timeout=30s");
    PARTICIPANTS.reset();
    PARTICIPANTS.answer(
        InterruptedTransfer.AC33_ACCEPTED_PAYMENT.only(QUERY), success("status", "ACCEPTED"));
    PARTICIPANTS.answer(
        InterruptedTransfer.AC35_RELEASE.only(PAYMENT), problem(422, "FAST_REJECTED"));
    PARTICIPANTS.onCall(CrashRecoveryIT::holdTheAnswerUntilTheCrash);

    var application = TRANSFER.start("crash-recovery-before-crash");
    for (var transfer : InterruptedTransfer.values()) {
      TRANSFER.save(transfer.id);
    }
    assertThat(REACHED_THE_CRASH.await(30, TimeUnit.SECONDS)).isTrue();
    await().atMost(Duration.ofSeconds(10)).until(TRANSFER::isWaitingToWrite);
    application.process().destroyForcibly().waitFor();
    outcomeBlocker.close();
    CRASHED.countDown();

    restartedAt = System.nanoTime();
    TRANSFER.start("crash-recovery-after-crash");
    // Bu havalenin kalan tek adımı sonucun yazılmasıdır; katılımcılara yeni çağrı yapmaz.
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> isFinished(InterruptedTransfer.AC35_OUTCOME));
    RESUMED_AT.put(InterruptedTransfer.AC35_OUTCOME.id, System.nanoTime());
  }

  @AfterAll
  static void stop() {
    CRASHED.countDown();
    TRANSFER.stop();
    PARTICIPANTS.shutdown();
  }

  @ParameterizedTest
  @EnumSource
  void ac33_ac34_ac35_transferEndsAsIfThereWereNoCrash(InterruptedTransfer transfer) {
    await().atMost(Duration.ofSeconds(60)).until(() -> isFinished(transfer));

    assertThat(PARTICIPANTS.callsFor(transfer.id)).isEqualTo(transfer.calls);
    assertThat(TRANSFER.stateOf(transfer.id))
        .isEqualTo(
            transfer == InterruptedTransfer.AC35_RELEASE
                ? "REJECTED FAST_REJECTED 1 olay"
                : "COMPLETED - 1 olay");
    assertThat(Duration.ofNanos(RESUMED_AT.get(transfer.id) - restartedAt))
        .isLessThan(Duration.ofSeconds(30));
  }

  private static void blockOutcome(UUID id) {
    try {
      outcomeBlocker = TRANSFER.blockOutcomeOf(id);
    } catch (SQLException e) {
      throw new AssertionError(e);
    }
  }

  private static boolean isFinished(InterruptedTransfer transfer) {
    return !TRANSFER.stateOf(transfer.id).startsWith("PENDING");
  }

  /** İstek katılımcıya ulaşmıştır, cevabı uygulamaya hiç ulaşmaz. */
  private static void holdTheAnswerUntilTheCrash(FakeParticipants.Call call) {
    if (CRASHED.getCount() == 0) {
      RESUMED_AT.putIfAbsent(call.transferId(), System.nanoTime());
      return;
    }
    if (call.transferId().equals(InterruptedTransfer.AC35_OUTCOME.id)) {
      if (call.operation().equals(CAPTURE)) {
        blockOutcome(call.transferId());
        REACHED_THE_CRASH.countDown();
      }
      return;
    }
    for (var transfer : InterruptedTransfer.values()) {
      if (transfer.id.equals(call.transferId())
          && transfer.interruptedCall.equals(call.operation())) {
        REACHED_THE_CRASH.countDown();
        try {
          CRASHED.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }
}
