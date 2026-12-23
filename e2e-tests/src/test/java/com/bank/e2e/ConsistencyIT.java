package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Para hiçbir yerde kaybolmaz ve çoğalmaz (SPEC 1, K1-K4). */
class ConsistencyIT extends BankingScenario {

  /** Karşı bankanın davranışı ve havalenin beklenen sonucu. */
  private enum Kind {
    ACCEPTED("{\"mode\":\"ACCEPT\"}", "COMPLETED"),
    REJECTED("{\"mode\":\"REJECT\"}", "REJECTED RECEIVER_ACCOUNT_CLOSED"),
    ANSWER_LOST("{\"mode\":\"ACCEPT_NO_RESPONSE\"}", "COMPLETED"),
    PAYMENT_LOST("{\"mode\":\"DROP_NO_RESPONSE\",\"times\":1}", "COMPLETED"),
    BRIEFLY_DOWN("{\"mode\":\"UNAVAILABLE\",\"times\":2}", "COMPLETED"),
    DOWN("{\"mode\":\"UNAVAILABLE\"}", "FAILED FAST_UNAVAILABLE"),
    TOO_EXPENSIVE("{\"mode\":\"ACCEPT\"}", "REJECTED INSUFFICIENT_FUNDS");

    private final String behavior;
    private final String outcome;

    Kind(String behavior, String outcome) {
      this.behavior = behavior;
      this.outcome = outcome;
    }
  }

  private record Started(Kind kind, String id) {}

  /** Beş hesaptan aynı anda; hesapların bakiyesi bütün havalelere yeter. */
  private final List<String> senders =
      IntStream.range(0, 5).mapToObj(i -> bank.openAccount("10000.00")).toList();

  @Test
  void ac37_hundredMixedTransfersKeepTheMoneyConsistent() throws Exception {
    var transfers = startTogether(100);

    await()
        .atMost(Duration.ofSeconds(120))
        .untilAsserted(() -> assertThat(count("transfer", "status = 'PENDING'")).isZero());

    assertThat(transfers)
        .allSatisfy(t -> assertThat(outcomeOf(t.id())).as("%s", t).isEqualTo(t.kind().outcome));
    var paid = ids(bank.fastGateway, "payment", "decision = 'ACCEPTED'");
    assertThat(paid)
        .containsExactlyInAnyOrderElementsOf(
            transfers.stream()
                .filter(t -> t.kind().outcome.equals("COMPLETED"))
                .map(Started::id)
                .toList());
    assertThat(ids(bank.account, "hold", "state = 'CAPTURED'"))
        .containsExactlyInAnyOrderElementsOf(paid);
    assertThat(ids(bank.account, "hold", "state = 'HELD'")).isEmpty();
    assertThat(sum(bank.account, "SELECT sum(held) FROM account WHERE iban IN (%s)")).isZero();
    var paidTotal =
        sum(
            bank.fastGateway,
            "SELECT sum(amount) FROM payment WHERE decision = 'ACCEPTED' AND sender_iban IN (%s)");
    assertThat(sum(bank.account, "SELECT sum(balance) FROM account WHERE iban IN (%s)"))
        .isEqualByComparingTo(new BigDecimal("50000.00").subtract(paidTotal));
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(
                    bank.notification.query(
                        "SELECT transfer_id FROM notification WHERE sender_iban IN (%s)"
                            .formatted(senderList())))
                .containsExactlyInAnyOrderElementsOf(transfers.stream().map(Started::id).toList()));
  }

  private List<Started> startTogether(int count) throws Exception {
    var requests =
        IntStream.range(0, count).<Callable<Started>>mapToObj(i -> () -> start(i)).toList();
    try (var threads = Executors.newFixedThreadPool(20)) {
      var started = new ArrayList<Started>();
      for (var request : threads.invokeAll(requests)) {
        started.add(request.get());
      }
      return started;
    }
  }

  private Started start(int number) {
    var kind = Kind.values()[number % Kind.values().length];
    var amount = kind == Kind.TOO_EXPENSIVE ? "20000.00" : "%d.%02d".formatted(10 + number, number);
    var created =
        bank.transfer.createTransfer(
            UUID.randomUUID().toString(),
            senders.get(number % senders.size()),
            bank.receiverThat(kind.behavior),
            amount);
    assertThat(created.status()).isEqualTo(202);
    return new Started(kind, created.json("/transferId"));
  }

  private String outcomeOf(String id) {
    return bank.transfer
        .query(
            "SELECT concat_ws(' ', status, failure_code) FROM transfer WHERE id = '%s'"
                .formatted(id))
        .getFirst();
  }

  private int count(String table, String condition) {
    return Integer.parseInt(
        bank.transfer
            .query(
                "SELECT count(*) FROM %s WHERE %s AND sender_iban IN (%s)"
                    .formatted(table, condition, senderList()))
            .getFirst());
  }

  private List<String> ids(BankingEnvironment.Service service, String table, String condition) {
    var sender = table.equals("hold") ? "iban" : "sender_iban";
    return service.query(
        "SELECT transfer_id FROM %s WHERE %s AND %s IN (%s)"
            .formatted(table, condition, sender, senderList()));
  }

  private BigDecimal sum(BankingEnvironment.Service service, String sql) {
    return new BigDecimal(service.query(sql.formatted(senderList())).getFirst());
  }

  private String senderList() {
    return "'" + String.join("', '", senders) + "'";
  }
}
