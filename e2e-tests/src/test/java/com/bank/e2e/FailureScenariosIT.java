package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Karşı bankanın reddettiği, cevap vermediği ve ulaşılamadığı havaleler (SPEC 14). */
class FailureScenariosIT extends BankingScenario {

  private final String sender = bank.openAccount("1000.00");

  @Test
  void ac07_rejectedPaymentGivesTheMoneyBack() {
    var id = startTransfer(sender, bank.receiverThat("{\"mode\":\"REJECT\"}"));

    awaitStatus(id, "REJECTED", Duration.ofSeconds(5));

    assertThat(bank.transfer.get("/transfers/" + id).json("/failureCode"))
        .isEqualTo("RECEIVER_ACCOUNT_CLOSED");
    assertBalance(sender, "1000.00", "0.00");
    awaitNotification(sender, "REJECTED");
  }

  @Test
  void ac14_acceptedPaymentWithoutAnswerIsNotSentAgain() {
    var id = startTransfer(sender, bank.receiverThat("{\"mode\":\"ACCEPT_NO_RESPONSE\"}"));

    awaitStatus(id, "COMPLETED", Duration.ofSeconds(20));

    assertThat(paymentsFrom(sender)).isEqualTo("1");
    assertBalance(sender, "900.00", "0.00");
  }

  @Test
  void ac15_lostPaymentIsSentAgain() {
    var id =
        startTransfer(sender, bank.receiverThat("{\"mode\":\"DROP_NO_RESPONSE\",\"times\":1}"));

    awaitStatus(id, "COMPLETED", Duration.ofSeconds(20));

    assertThat(bank.fastGateway.countInLog(id + " mode=DROP_NO_RESPONSE")).isEqualTo(1);
    assertThat(paymentsFrom(sender)).isEqualTo("1");
    assertBalance(sender, "900.00", "0.00");
  }

  /**
   * İlk istek kaybolur, sonraki dördü 503 alır; bloke, karşı banka düzelene kadar yerinde kalır.
   */
  @Test
  void ac16_holdStaysWhileThePaymentIsUncertain() {
    var receiver = bank.receiverThat("{\"mode\":\"DROP_NO_RESPONSE\"}");
    var id = startTransfer(sender, receiver);
    awaitAnswers(id, "DROP_NO_RESPONSE", 1);
    bank.setBehavior(receiver, "{\"mode\":\"UNAVAILABLE\"}");

    awaitAnswers(id, "UNAVAILABLE", 4);

    await()
        .during(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(4))
        .untilAsserted(() -> {
          assertStatus(id, "PENDING");
          assertBalance(sender, "1000.00", "100.00");
        });
    bank.setBehavior(receiver, "{\"mode\":\"ACCEPT\"}");
    awaitStatus(id, "COMPLETED", Duration.ofSeconds(40));
    assertThat(paymentsFrom(sender)).isEqualTo("1");
    assertBalance(sender, "900.00", "0.00");
  }

  private void awaitAnswers(String transferId, String mode, int count) {
    await()
        .atMost(Duration.ofSeconds(40))
        .untilAsserted(() ->
            assertThat(bank.fastGateway.countInLog(transferId + " mode=" + mode)).isEqualTo(count));
  }
}
