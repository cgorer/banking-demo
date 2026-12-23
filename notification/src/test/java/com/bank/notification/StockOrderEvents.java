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

/** Debezium'un {@code stock-order.events} topic'ine yazdığı mesajlar. */
final class StockOrderEvents {

  static final String TOPIC = "stock-order.events";
  static final String SENDER = "TR060006200000000000001001";

  private StockOrderEvents() {}

  /**
   * 100 TL'den 2 adet THYAO. Hep aynı partition'a yazılır; mesajlar yazıldıkları sırayla okunur.
   *
   * @param failureCode başarılı sonuçta {@code null}
   */
  static ProducerRecord<String, String> finished(UUID orderId, String outcome, String failureCode) {
    var value =
        """
        {"orderId": "%s", "senderIban": "%s", "symbol": "THYAO", "quantity": 2, "price": "100.00",\
         "amount": "200.00", "outcome": "%s", "failureCode": %s,\
         "occurredAt": "2026-12-23T09:15:30.123456Z"}\
        """
            .formatted(
                orderId, SENDER, outcome, failureCode == null ? null : "\"" + failureCode + "\"");
    assertMatchesContract(value);
    return message(orderId, value);
  }

  static ProducerRecord<String, String> message(UUID orderId, String value) {
    var message = new ProducerRecord<>(TOPIC, 0, orderId.toString(), value);
    message.headers().add("id", bytes(UUID.randomUUID().toString()));
    message.headers().add("eventType", bytes("StockOrderFinished"));
    return message;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static void assertMatchesContract(String value) {
    try {
      var contract = Files.readString(Path.of("..", "contracts", "stock-order-events.schema.json"));
      var schema =
          SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(contract);
      assertThat(schema.validate(value, InputFormat.JSON)).as(value).isEmpty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
