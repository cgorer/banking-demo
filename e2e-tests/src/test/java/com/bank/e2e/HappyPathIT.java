package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HappyPathIT extends BankingScenario {

  private static final String RECEIVER = "TR540006400000000000002001";

  private final String key = UUID.randomUUID().toString();

  @Test
  void ac01_moneyLeavesTheAccountOnceAndTheCustomerIsNotified() {
    var sender = bank.openAccount("1000.00");

    var created = bank.transfer.createTransfer(key, sender, RECEIVER, "100.00");

    assertThat(created.status()).isEqualTo(202);
    var id = created.json("/transferId");
    awaitStatus(id, "COMPLETED", Duration.ofSeconds(5));
    // Kimliği transfer gönderir, fraud her log satırının başına yazar.
    assertThat(bank.fraud.logs()).contains("[" + id + "]");
    assertBalance(sender, "900.00", "0.00");
    assertThat(
            bank.fastGateway.query(
                "SELECT decision FROM payment WHERE transfer_id = '%s'".formatted(id)))
        .containsExactly("ACCEPTED");
    assertThat(paymentsFrom(sender)).isEqualTo("1");
    // Bildirim, müşteri COMPLETED gördükten sonra Kafka üzerinden gider.
    awaitNotification(sender, "COMPLETED");
  }

  @Test
  void ac25_repeatedRequestMovesTheMoneyOnce() {
    var sender = bank.openAccount("1000.00");

    var first = bank.transfer.createTransfer(key, sender, RECEIVER, "100.00");
    var second = bank.transfer.createTransfer(key, sender, RECEIVER, "100.00");
    awaitStatus(first.json("/transferId"), "COMPLETED", Duration.ofSeconds(5));
    var afterCompletion = bank.transfer.createTransfer(key, sender, RECEIVER, "100.00");

    assertThat(second.json("/transferId")).isEqualTo(first.json("/transferId"));
    assertThat(afterCompletion.json("/transferId")).isEqualTo(first.json("/transferId"));
    assertThat(afterCompletion.json("/status")).isEqualTo("COMPLETED");
    assertThat(
            bank.transfer.query(
                "SELECT count(*) FROM transfer WHERE sender_iban = '%s'".formatted(sender)))
        .containsExactly("1");
    assertBalance(sender, "900.00", "0.00");
    assertThat(paymentsFrom(sender)).isEqualTo("1");
  }

  /** Aynı DNS adının arkasında üç {@code account} örneği var; hepsi iş yapmalı. */
  @Test
  void ac66_callsAreSpreadOverEveryAccountInstance() {
    var sender = bank.openAccount("10000.00");

    // Başka bir test örnek öldürdüyse trafiğe dönmesi beklenir (CrashIT).
    awaitCallsOnEveryAccountInstance(sender, RECEIVER, Duration.ofSeconds(60));
  }

  /** Ortam açılırken üçer örnek aynı boş veritabanını kurmaya çalışmıştır. */
  @Test
  void migrationsRunOnceWhenInstancesStartTogether() {
    for (var service : List.of(bank.account, bank.transfer)) {
      assertThat(service.query("SELECT version FROM flyway_schema_history"))
          .isNotEmpty()
          .doesNotHaveDuplicates();
      assertThat(service.query("SELECT version FROM flyway_schema_history WHERE NOT success"))
          .isEmpty();
    }
  }
}
