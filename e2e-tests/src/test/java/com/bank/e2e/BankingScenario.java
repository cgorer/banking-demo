package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;

/** Uçtan uca testlerin ortak ortamı ve paranın yerini soran kontroller. */
abstract class BankingScenario {

  final BankingEnvironment bank = BankingEnvironment.shared();

  /**
   * @return 100,00 TL'lik yeni havalenin kimliği
   */
  String startTransfer(String sender, String receiver) {
    var created =
        bank.transfer.createTransfer(UUID.randomUUID().toString(), sender, receiver, "100.00");
    assertThat(created.status()).isEqualTo(202);
    return created.json("/transferId");
  }

  /** Hesapta havaleler boyunca yetecek para olmalıdır. */
  void awaitCallsOnEveryAccountInstance(String sender, String receiver, Duration atMost) {
    var ids = new ArrayList<String>();
    await()
        .atMost(atMost)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(() -> {
          ids.add(startTransfer(sender, receiver));
          assertThat(bank.account.logsOfInstances())
              .hasSize(3)
              .allMatch(logs -> ids.stream().anyMatch(id -> logs.contains("[" + id + "]")));
        });
    ids.forEach(id -> awaitStatus(id, "COMPLETED", Duration.ofSeconds(15)));
  }

  void awaitStatus(String transferId, String status, Duration atMost) {
    await().atMost(atMost).untilAsserted(() -> assertStatus(transferId, status));
  }

  void assertStatus(String transferId, String status) {
    assertThat(bank.transfer.get("/transfers/" + transferId).json("/status")).isEqualTo(status);
  }

  String startStockOrder(String sender, String symbol, int quantity, String price) {
    var created =
        bank.transfer.createStockOrder(
            UUID.randomUUID().toString(), sender, symbol, quantity, price);
    assertThat(created.status()).isEqualTo(202);
    return created.json("/orderId");
  }

  void awaitOrder(String orderId, String status, Duration atMost) {
    await()
        .atMost(atMost)
        .untilAsserted(() ->
            assertThat(bank.transfer.get("/stock-orders/" + orderId).json("/status"))
                .isEqualTo(status));
  }

  String executedOrdersOf(String sender) {
    return bank.stock
        .query(
            "SELECT count(*) FROM stock_order WHERE decision = 'EXECUTED' AND sender_iban = '%s'"
                .formatted(sender))
        .getFirst();
  }

  void assertBalance(String iban, String balance, String held) {
    var account = bank.account.get("/accounts/" + iban);
    assertThat(account.json("/balance")).isEqualTo(balance);
    assertThat(account.json("/held")).isEqualTo(held);
  }

  String paymentsFrom(String sender) {
    return bank.fastGateway
        .query("SELECT count(*) FROM payment WHERE sender_iban = '%s'".formatted(sender))
        .getFirst();
  }

  /** Karşı banka parayı almıştır; simülatör cevap vermiyorsa {@code transfer} hâlâ bekliyordur. */
  void awaitPaymentFrom(String sender) {
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(50))
        .untilAsserted(() -> assertThat(paymentsFrom(sender)).isEqualTo("1"));
  }

  void awaitNotification(String sender, String outcome) {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(
                    bank.notification.query(
                        "SELECT outcome FROM notification WHERE sender_iban = '%s'"
                            .formatted(sender)))
                .containsExactly(outcome));
  }
}
