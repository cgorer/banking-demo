package com.bank.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;

/** Debezium'un {@code transfer.events} topic'ine yazdığı mesajlar. */
final class TransferEvents {

  static final String TOPIC = "transfer.events";
  static final String SENDER = "TR060006200000000000001001";
  static final String RECEIVER = "TR540006400000000000002001";

  private TransferEvents() {}

  /**
   * Hep aynı partition'a yazılır; böylece testteki mesajlar yazıldıkları sırayla okunur.
   *
   * @param failureCode başarılı sonuçta {@code null}
   */
  static ProducerRecord<String, String> finished(
      UUID transferId, String amount, String outcome, String failureCode) {
    var value =
        """
        {"transferId": "%s", "senderIban": "%s", "receiverIban": "%s", "amount": "%s",
         "outcome": "%s", "failureCode": %s, "occurredAt": "2026-12-23T09:15:30.123456Z"}\
        """
            .formatted(
                transferId,
                SENDER,
                RECEIVER,
                amount,
                outcome,
                failureCode == null ? null : "\"" + failureCode + "\"");
    assertMatchesContract(value);
    return message(transferId, value);
  }

  static ProducerRecord<String, String> message(UUID transferId, String value) {
    var message = new ProducerRecord<>(TOPIC, 0, transferId.toString(), value);
    message.headers().add("id", bytes(UUID.randomUUID().toString()));
    message.headers().add("eventType", bytes("TransferFinished"));
    return message;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static void assertMatchesContract(String value) {
    try {
      var contract = Files.readString(Path.of("..", "contracts", "transfer-events.schema.json"));
      var schema =
          SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(contract);
      assertThat(schema.validate(value, InputFormat.JSON)).as(value).isEmpty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
