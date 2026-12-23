package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.RELEASE;
import static com.bank.transfer.workflow.FakeParticipants.problem;
import static com.bank.transfer.workflow.FakeParticipants.success;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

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
 * Paketlenmiş uygulama, uzak çağrıların cevabını beklerken {@code SIGKILL} ile öldürülür ve yeniden
 * açılır (SPEC-temporal 3.7). Her havale başka bir adımda yakalanır; hepsi aynı çökmeyi yaşar.
 */
class CrashRecoveryIT {

  private static final TransferProcesses TRANSFER = new TransferProcesses();
  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();

  private static final CountDownLatch REACHED_THE_CRASH =
      new CountDownLatch(InterruptedTransfer.values().length);
  private static final CountDownLatch CRASHED = new CountDownLatch(1);
  private static final Map<UUID, Long> RESUMED_AT = new ConcurrentHashMap<>();

  private static long restartedAt;

  /** Çökme anında cevabı beklenen çağrı ve havalenin bütün çağrıları, çökmeden öncekiler dahil. */
  private enum InterruptedTransfer {
    AC35_FRAUD(FRAUD_CHECK, FRAUD_CHECK, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION),
    AC35_HOLD(HOLD, FRAUD_CHECK, HOLD, HOLD, PAYMENT, CAPTURE, NOTIFICATION),
    AC33_ACCEPTED_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE, NOTIFICATION),
    AC34_LOST_PAYMENT(PAYMENT, FRAUD_CHECK, HOLD, PAYMENT, QUERY, PAYMENT, CAPTURE, NOTIFICATION),
    AC35_CAPTURE(CAPTURE, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, CAPTURE, NOTIFICATION),
    AC35_NOTIFICATION(
        NOTIFICATION, FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION, NOTIFICATION),
    AC35_RELEASE(RELEASE, FRAUD_CHECK, HOLD, PAYMENT, RELEASE, RELEASE, NOTIFICATION);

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
        "--participants.fast-gateway.response-timeout=30s",
        "--participants.notification.response-timeout=30s");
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
    application.process().destroyForcibly().waitFor();
    CRASHED.countDown();

    restartedAt = System.nanoTime();
    TRANSFER.start("crash-recovery-after-crash");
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
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> TRANSFER.stateOf(transfer.id).endsWith("SENT"));

    assertThat(PARTICIPANTS.callsFor(transfer.id)).isEqualTo(transfer.calls);
    assertThat(TRANSFER.stateOf(transfer.id))
        .isEqualTo(
            transfer == InterruptedTransfer.AC35_RELEASE
                ? "REJECTED FAST_REJECTED SENT"
                : "COMPLETED - SENT");
    assertThat(Duration.ofNanos(RESUMED_AT.get(transfer.id) - restartedAt))
        .isLessThan(Duration.ofSeconds(30));
  }

  /** İstek katılımcıya ulaşmıştır, cevabı uygulamaya hiç ulaşmaz. */
  private static void holdTheAnswerUntilTheCrash(FakeParticipants.Call call) {
    if (CRASHED.getCount() == 0) {
      RESUMED_AT.putIfAbsent(call.transferId(), System.nanoTime());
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
