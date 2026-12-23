package com.bank.notification;

import static com.bank.notification.TransferEvents.RECEIVER;
import static com.bank.notification.TransferEvents.SENDER;
import static com.bank.notification.TransferEvents.finished;
import static com.bank.notification.TransferEvents.message;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;

/** Bildirim {@code transfer.events} topic'inden oluşur (SPEC 18.3.4). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(InfrastructureTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class TransferEventsIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired KafkaTemplate<String, String> kafka;

  private final UUID transferId = UUID.randomUUID();

  @Test
  void ac38_completedTransferIsRecordedAsACustomerMessage(CapturedOutput output) {
    publish(finished(transferId, "1250.00", "COMPLETED", null));

    awaitNotification(transferId);

    assertThat(savedMessages(transferId))
        .containsExactly("TR54 **** 2001 hesabına 1.250,00 TL FAST havaleniz gönderildi.");
    assertThat(
            jdbc.sql(
                    """
                    SELECT concat_ws(' ', sender_iban, receiver_iban, amount, outcome, failure_code)
                    FROM notification WHERE transfer_id = ?
                    """)
                .param(transferId)
                .query(String.class)
                .single())
        .isEqualTo(SENDER + " " + RECEIVER + " 1250.00 COMPLETED");
    assertThat(output.getAll()).doesNotContain(SENDER, RECEIVER);
  }

  @ParameterizedTest
  @CsvSource({"REJECTED,INSUFFICIENT_FUNDS", "FAILED,FAST_UNAVAILABLE"})
  void ac38_failureIsRecordedWithItsReason(String outcome, String failureCode) {
    publish(finished(transferId, "100.00", outcome, failureCode));

    awaitNotification(transferId);

    assertThat(savedMessages(transferId))
        .singleElement()
        .asString()
        .contains("yapılamadı", "Hesabınızdan para düşmedi.");
    assertThat(
            jdbc.sql(
                    "SELECT outcome || ' ' || failure_code FROM notification WHERE transfer_id = ?")
                .param(transferId)
                .query(String.class)
                .single())
        .isEqualTo(outcome + " " + failureCode);
  }

  @Test
  void ac55_repeatedEventLeavesASingleNotification(CapturedOutput output) {
    var event = finished(transferId, "100.00", "COMPLETED", null);
    publish(event);
    publish(event);

    awaitEverythingBeforeThisIsRead();

    assertHandledOnceWithoutErrors(output);
  }

  @Test
  void notificationAlreadySentOverRestIsNotAProblem(CapturedOutput output) {
    var response = sendOverRest();
    publish(finished(transferId, "100.00", "COMPLETED", null));

    awaitEverythingBeforeThisIsRead();

    assertThat(response.status()).isEqualTo(200);
    assertHandledOnceWithoutErrors(output);
  }

  @Test
  void restCallAfterTheEventIsNotAProblem(CapturedOutput output) {
    publish(finished(transferId, "100.00", "COMPLETED", null));
    awaitNotification(transferId);

    assertThat(sendOverRest().status()).isEqualTo(200);
    assertHandledOnceWithoutErrors(output);
  }

  @Test
  void unknownFieldIsIgnored() {
    var value = finished(transferId, "100.00", "COMPLETED", null).value();
    publish(message(transferId, value.replaceFirst("\\{", "{\"yeniAlan\": {\"a\": 1}, ")));

    awaitNotification(transferId);
  }

  private void publish(ProducerRecord<String, String> event) {
    kafka.send(event).join();
  }

  private NotificationClient.Response sendOverRest() {
    return new NotificationClient(port)
        .send(
            transferId.toString(), NotificationClient.body(RECEIVER, "100.00", "COMPLETED", null));
  }

  /** Mesajlar sırayla okunur: sonradan yazılan işlendiyse öncekiler de işlenmiştir. */
  private void awaitEverythingBeforeThisIsRead() {
    var last = UUID.randomUUID();
    publish(finished(last, "1.00", "COMPLETED", null));
    awaitNotification(last);
  }

  private void awaitNotification(UUID id) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(savedMessages(id)).hasSize(1));
  }

  private void assertHandledOnceWithoutErrors(CapturedOutput output) {
    assertThat(savedMessages(transferId)).hasSize(1);
    assertThat(output.getOut().lines().filter(line -> line.contains(transferId.toString())))
        .singleElement()
        .asString()
        .contains("INFO", "Bildirim gönderildi");
    assertThat(output.getAll()).doesNotContain("ERROR", "Exception");
  }

  private List<String> savedMessages(UUID id) {
    return jdbc.sql("SELECT message FROM notification WHERE transfer_id = ?")
        .param(id)
        .query(String.class)
        .list();
  }
}
