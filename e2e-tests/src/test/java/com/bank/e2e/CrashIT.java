package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Süren havaleler varken konteynerler durdurulur ya da öldürülür. Araya girmek için karşı bankanın
 * parayı alıp cevap vermediği, {@code transfer}'in 5 saniye beklediği an kullanılır.
 */
class CrashIT extends BankingScenario {

  private static final String ACCEPT_NO_RESPONSE = "{\"mode\":\"ACCEPT_NO_RESPONSE\"}";

  private final String sender = bank.openAccount("1000.00");

  @AfterEach
  void startStopped() {
    bank.startStopped();
  }

  @Test
  void ac33_transferKilledDuringThePaymentContinuesAfterRestart() {
    var id = startTransfer(sender, bank.receiverThat(ACCEPT_NO_RESPONSE));
    awaitPaymentFrom(sender);

    bank.transfer.kill();
    bank.startStopped();

    assertStatus(id, "PENDING");
    awaitStatus(id, "COMPLETED", Duration.ofSeconds(30));
    assertThat(paymentsFrom(sender)).isEqualTo("1");
    assertBalance(sender, "900.00", "0.00");
  }

  @Test
  void ac20_captureIsRepeatedUntilAccountIsBack() {
    var failedCaptures = bank.transfer.countInLog("activityType=CaptureHold");
    var id = startTransfer(sender, bank.receiverThat(ACCEPT_NO_RESPONSE));
    awaitPaymentFrom(sender);

    bank.account.stop();
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(bank.transfer.countInLog("activityType=CaptureHold"))
                .isGreaterThanOrEqualTo(failedCaptures + 2));
    assertStatus(id, "PENDING");
    bank.startStopped();

    awaitStatus(id, "COMPLETED", Duration.ofSeconds(60));
    assertBalance(sender, "900.00", "0.00");
    assertThat(bank.account.query("SELECT state FROM hold WHERE transfer_id = '" + id + "'"))
        .containsExactly("CAPTURED");
  }

  /** Diğer iki örneğe giden bağlantılar sağlam kalsa da dönen örnek yeniden iş almalıdır. */
  @Test
  void ac66_restartedAccountInstanceGetsCallsAgain() {
    var customer = bank.openAccount("100000.00");
    var receiver = bank.receiverThat("{\"mode\":\"ACCEPT\"}");
    // Üç transfer örneği de bağlanmış olmalı; ilk kez bağlanan, dönen örneği zaten görür.
    completeTransfers(30, customer, receiver);
    bank.account.killOneInstance();
    // JVM çözdüğü adresi 30 sn saklar. Daha kısa kesintide transfer örneği zaten unutmaz.
    var outageEnds = System.nanoTime() + Duration.ofSeconds(45).toNanos();
    while (System.nanoTime() < outageEnds) {
      completeTransfers(1, customer, receiver);
    }
    bank.startStopped();

    awaitCallsOnEveryAccountInstance(customer, receiver, Duration.ofSeconds(90));
  }

  /** Biri Temporal kapanmadan önce başlamış, diğeri kapalıyken alınmış iki havale. */
  @Test
  void ac39_transfersContinueWhenTemporalIsBack() {
    var running = startTransfer(sender, bank.receiverThat(ACCEPT_NO_RESPONSE));
    awaitPaymentFrom(sender);
    bank.stopTemporal();

    var otherSender = bank.openAccount("1000.00");
    var startedAt = System.nanoTime();
    var waiting = startTransfer(otherSender, bank.receiverThat("{\"mode\":\"ACCEPT\"}"));
    assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(5));
    assertStatus(waiting, "PENDING");
    assertStatus(running, "PENDING");
    bank.startStopped();

    awaitStatus(waiting, "COMPLETED", Duration.ofSeconds(60));
    awaitStatus(running, "COMPLETED", Duration.ofSeconds(60));
    assertThat(paymentsFrom(sender)).isEqualTo("1");
    assertThat(paymentsFrom(otherSender)).isEqualTo("1");
    assertBalance(sender, "900.00", "0.00");
    assertBalance(otherSender, "900.00", "0.00");
  }

  private void completeTransfers(int count, String customer, String receiver) {
    var ids = Stream.generate(() -> startTransfer(customer, receiver)).limit(count).toList();
    ids.forEach(id -> awaitStatus(id, "COMPLETED", Duration.ofSeconds(30)));
  }
}
