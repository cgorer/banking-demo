package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Gerçek {@code account} ve {@code stock} ile hisse alımı (SPEC-hisse 4.2). */
class StockOrderIT extends BankingScenario {

  private final String sender = bank.openAccount("1000.00");

  @Test
  void moneyLeavesTheAccountOnceAndTheCustomerIsNotified() {
    var id = order(bank.symbolThat("{\"mode\":\"ACCEPT\"}"), 3, "100.25");

    awaitOrder(id, "COMPLETED", Duration.ofSeconds(10));

    assertBalance(sender, "699.25", "0.00");
    assertThat(executedOrders()).isEqualTo("1");
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(
                    bank.notification.query(
                        "SELECT outcome FROM stock_order_notification WHERE order_id = '%s'"
                            .formatted(id)))
                .containsExactly("COMPLETED"));
  }

  @Test
  void ac49_executedOrderWithoutAnswerIsNotPlacedAgain() {
    var id = order(bank.symbolThat("{\"mode\":\"ACCEPT_NO_RESPONSE\"}"), 3, "100.00");

    awaitOrder(id, "COMPLETED", Duration.ofSeconds(20));

    assertThat(executedOrders()).isEqualTo("1");
    assertBalance(sender, "700.00", "0.00");
  }

  /** Bakiyenin tamamı bloke edilmişti; ret görünür görünmez FAST'e yeter. */
  @Test
  void ac50_moneyOfARejectedOrderCanBeSentAtOnce() {
    var id = order(bank.symbolThat("{\"mode\":\"REJECT\"}"), 10, "100.00");
    awaitOrder(id, "REJECTED", Duration.ofSeconds(10));

    var transfer =
        bank.transfer.createTransfer(
            UUID.randomUUID().toString(), sender, "TR540006400000000000002001", "1000.00");

    awaitStatus(transfer.json("/transferId"), "COMPLETED", Duration.ofSeconds(10));
    assertThat(bank.transfer.get("/stock-orders/" + id).json("/failureCode"))
        .isEqualTo("STOCK_REJECTED");
    assertBalance(sender, "0.00", "0.00");
  }

  private String order(String symbol, int quantity, String price) {
    var created =
        bank.transfer.createStockOrder(
            UUID.randomUUID().toString(), sender, symbol, quantity, price);
    assertThat(created.status()).isEqualTo(202);
    return created.json("/orderId");
  }

  private void awaitOrder(String id, String status, Duration atMost) {
    await()
        .atMost(atMost)
        .untilAsserted(() ->
            assertThat(bank.transfer.get("/stock-orders/" + id).json("/status")).isEqualTo(status));
  }

  private String executedOrders() {
    return bank.stock
        .query(
            "SELECT count(*) FROM stock_order WHERE decision = 'EXECUTED' AND sender_iban = '%s'"
                .formatted(sender))
        .getFirst();
  }
}
