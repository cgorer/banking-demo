package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * Aynı hesaptan aynı anda FAST ve hisse alımı; üç {@code transfer} ve üç {@code account} örneğiyle
 * (SPEC-hisse 3, K5). Her istek ayrı iş parçacığından, hepsi birlikte gönderilir.
 */
class SharedBalanceIT extends BankingScenario {

  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String SYMBOL = "THYAO";
  private static final int REQUESTS_OF_EACH_KIND = 100;

  private final String sender = bank.openAccount("1000.00");

  @AfterEach
  void startStopped() {
    bank.startStopped();
  }

  /**
   * İki istek farklı {@code transfer} örneklerine gider; blokeleri hesabın satırında buluşur ve
   * birlikte serbest kalır.
   */
  @RepeatedTest(value = 20, failureThreshold = 1)
  void ac44_onlyOneOfTwoRequestsFitsTheBalance() throws Exception {
    bank.releaseTogether(
        sender, 2, () -> sendTogether(List.of(() -> transfer("700.00"), () -> order(5))));

    awaitAllFinished(Duration.ofSeconds(30));

    var outcomes = outcomes();
    assertThat(outcomes).isEqualTo(Map.of("COMPLETED", 1L, "REJECTED INSUFFICIENT_FUNDS", 1L));
    var transferWon = paymentsFrom(sender).equals("1");
    assertThat(executedOrdersOf(sender)).isEqualTo(transferWon ? "0" : "1");
    assertBalance(sender, transferWon ? "300.00" : "500.00", "0.00");
  }

  @Test
  void ac45_ac46_balanceIsSpentExactlyOnceUnderLoad() throws Exception {
    try (var background = Executors.newSingleThreadExecutor()) {
      var stop = new CountDownLatch(1);
      var observed = watchBalance(background, stop);
      try {
        sendTogether(load());
        awaitAllFinished(Duration.ofSeconds(90));
      } finally {
        stop.countDown();
      }

      // İzleme gerçekten yük sürerken yapılmış: arada bloke görülmüş, bozuk an görülmemiş.
      assertThat(observed.get())
          .anyMatch(account -> account.held().signum() > 0)
          .allSatisfy(account -> {
            assertThat(account.balance()).isNotNegative();
            assertThat(account.held()).isNotNegative().isLessThanOrEqualTo(account.balance());
          });
    }

    assertThat(outcomes()).isEqualTo(Map.of("COMPLETED", 10L, "REJECTED INSUFFICIENT_FUNDS", 190L));
    assertMoneyMatchesTheOutcomes();
    assertBalance(sender, "0.00", "0.00");
  }

  @Test
  void ac47_uncertainTransferDoesNotBlockTheRestOfTheBalance() throws Exception {
    var receiver = bank.receiverThat("{\"mode\":\"DROP_NO_RESPONSE\"}");
    var transfer =
        bank.transfer
            .createTransfer(UUID.randomUUID().toString(), sender, receiver, "700.00")
            .json("/transferId");
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> bank.fastGateway.countInLog(transfer + " mode=DROP_NO_RESPONSE") > 0);

    var order = startStockOrder(sender, SYMBOL, 3, "100.00");

    awaitOrder(order, "COMPLETED", Duration.ofSeconds(5));
    assertStatus(transfer, "PENDING");
    assertBalance(sender, "700.00", "700.00");
    bank.setBehavior(receiver, "{\"mode\":\"ACCEPT\"}");
    awaitStatus(transfer, "COMPLETED", Duration.ofSeconds(60));
    assertBalance(sender, "0.00", "0.00");
  }

  @Test
  void ac48_everyRequestFinishesWhenATransferInstanceDies() throws Exception {
    killDuringLoad(bank.transfer);
  }

  @Test
  void ac48_everyRequestFinishesWhenAnAccountInstanceDies() throws Exception {
    killDuringLoad(bank.account);
  }

  /** Teknik hata ({@code FAILED}) burada olabilir; para yine de tutmalıdır. */
  private void killDuringLoad(BankingEnvironment.Service service) throws Exception {
    try (var background = Executors.newSingleThreadExecutor()) {
      var killed =
          background.submit(() -> {
            await()
                .pollInSameThread()
                .pollInterval(Duration.ofMillis(20))
                .atMost(Duration.ofSeconds(30))
                .until(() -> holds() >= 20);
            service.killOneInstance();
            return holds();
          });
      sendTogether(load());
      assertThat(killed.get()).as("öldürüldüğünde karar verilmiş bloke").isLessThan(200);
    }

    awaitAllFinished(Duration.ofSeconds(120));
    bank.startStopped(); // Aşağıdaki sorgular ölü örneğe gitmesin.

    assertThat(outcomes().values().stream().mapToLong(Long::longValue).sum()).isEqualTo(200);
    assertMoneyMatchesTheOutcomes();
  }

  // --- İstekler ---

  private List<Supplier<BankingEnvironment.Response>> load() {
    return IntStream.range(0, REQUESTS_OF_EACH_KIND)
        .boxed()
        .<Supplier<BankingEnvironment.Response>>mapMulti((i, requests) -> {
          requests.accept(() -> transfer("100.00"));
          requests.accept(() -> order(1));
        })
        .toList();
  }

  private BankingEnvironment.Response transfer(String amount) {
    return untilAnswered(key -> bank.transfer.createTransfer(key, sender, RECEIVER, amount));
  }

  /** Bir adet 100,00 TL. */
  private BankingEnvironment.Response order(int quantity) {
    return untilAnswered(
        key -> bank.transfer.createStockOrder(key, sender, SYMBOL, quantity, "100.00"));
  }

  /** Örnek istek sırasında ölürse müşteri aynı anahtarla sıradaki örneği dener. */
  private static BankingEnvironment.Response untilAnswered(
      Function<String, BankingEnvironment.Response> request) {
    var key = UUID.randomUUID().toString();
    for (var attempt = 1; ; attempt++) {
      try {
        return request.apply(key);
      } catch (UncheckedIOException e) {
        if (attempt == 10) {
          throw e;
        }
      }
    }
  }

  private static Void sendTogether(List<Supplier<BankingEnvironment.Response>> requests)
      throws Exception {
    var start = new CountDownLatch(1);
    try (var threads = Executors.newFixedThreadPool(requests.size())) {
      var answers = new ArrayList<Future<BankingEnvironment.Response>>();
      for (var request : requests) {
        answers.add(
            threads.submit(() -> {
              start.await();
              return request.get();
            }));
      }
      start.countDown();
      for (var answer : answers) {
        assertThat(answer.get().status()).isEqualTo(202);
      }
      return null;
    }
  }

  // --- Sonuçlar ---

  private record Balance(BigDecimal balance, BigDecimal held) {}

  /** Her okuma tek satırın tek andaki halidir. */
  private Future<List<Balance>> watchBalance(ExecutorService background, CountDownLatch stop) {
    return background.submit(() -> {
      var observed = new ArrayList<Balance>();
      while (stop.getCount() > 0) {
        var row =
            bank.account
                .query("SELECT balance || ' ' || held FROM account WHERE iban = '" + sender + "'")
                .getFirst()
                .split(" ");
        observed.add(new Balance(new BigDecimal(row[0]), new BigDecimal(row[1])));
      }
      return observed;
    });
  }

  private void awaitAllFinished(Duration atMost) {
    await().atMost(atMost).untilAsserted(() -> assertThat(outcomes()).doesNotContainKey("PENDING"));
  }

  /**
   * {@code COMPLETED} ya da {@code REJECTED INSUFFICIENT_FUNDS} gibi, havale ve emirler birlikte.
   */
  private Map<String, Long> outcomes() {
    return bank
        .transfer
        .query(
            """
            SELECT concat_ws(' ', status, failure_code) FROM transfer WHERE sender_iban = '%1$s'
            UNION ALL
            SELECT concat_ws(' ', status, failure_code) FROM stock_order WHERE sender_iban = '%1$s'
            """
                .formatted(sender))
        .stream()
        .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
  }

  private int holds() {
    return Integer.parseInt(
        bank.account.query("SELECT count(*) FROM hold WHERE iban = '" + sender + "'").getFirst());
  }

  /** 100,00 TL'lik her tamamlanan işlem bir kez gitmiş ve hesaptan bir kez düşmüştür. */
  private void assertMoneyMatchesTheOutcomes() {
    var completed = outcomes().getOrDefault("COMPLETED", 0L);
    assertThat(completed).isBetween(1L, 10L);
    assertThat(Long.parseLong(paymentsFrom(sender)) + Long.parseLong(executedOrdersOf(sender)))
        .isEqualTo(completed);
    assertThat(
            bank.account.query(
                "SELECT count(*) FROM hold WHERE state = 'CAPTURED' AND iban = '" + sender + "'"))
        .containsExactly(completed.toString());
    assertBalance(sender, "%d.00".formatted(1000 - 100 * completed), "0.00");
  }
}
