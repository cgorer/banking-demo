package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Bildirim yolu kesikken para hareketi sürer; yol açılınca bildirimler kendiliğinden gider. */
class NotificationOutageIT {

  private static final String RECEIVER = "TR540006400000000000002001";

  private final BankingEnvironment bank = BankingEnvironment.shared();
  private final String sender = bank.openAccount("5000.00");

  @AfterEach
  void startStopped() {
    bank.startStopped();
  }

  @Test
  void ac54_transfersCompleteWithoutNotificationAndEachIsNotifiedOnceLater() {
    bank.notification.stop();
    var ids = completeTransfers(20);
    assertThat(notified()).isEmpty();

    bank.startStopped();

    awaitNotificationsOf(ids);
    var logs = bank.notification.logs();
    assertThat(ids)
        .allSatisfy(id ->
            assertThat(logs.lines().filter(line -> line.contains("Bildirim gönderildi")))
                .filteredOn(line -> line.contains(id))
                .hasSize(1));
  }

  @Test
  void ac56_transfersCompleteWhileKafkaIsDown() {
    bank.stopKafka();
    var ids = completeTransfers(5);
    assertThat(notified()).isEmpty();

    bank.startStopped();

    awaitNotificationsOf(ids);
  }

  @Test
  void ac56_transfersCompleteWhileDebeziumIsDown() {
    bank.stopDebezium();
    var ids = completeTransfers(5);
    assertThat(notified()).isEmpty();

    bank.startStopped();

    awaitNotificationsOf(ids);
  }

  private List<String> completeTransfers(int count) {
    var ids =
        Stream.generate(() ->
                bank.transfer
                    .createTransfer(UUID.randomUUID().toString(), sender, RECEIVER, "100.00")
                    .json("/transferId"))
            .limit(count)
            .toList();
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(ids)
                .allSatisfy(id ->
                    assertThat(bank.transfer.get("/transfers/" + id).json("/status"))
                        .isEqualTo("COMPLETED")));
    return ids;
  }

  private void awaitNotificationsOf(List<String> ids) {
    await()
        .atMost(Duration.ofSeconds(90))
        .untilAsserted(() -> assertThat(notified()).containsExactlyInAnyOrderElementsOf(ids));
  }

  private List<String> notified() {
    return bank.notification.query(
        "SELECT transfer_id FROM notification WHERE sender_iban = '%s' AND outcome = 'COMPLETED'"
            .formatted(sender));
  }
}
