package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Outbox satırı gerçek Debezium ile Kafka'ya ulaşır (SPEC 18.3.3). */
class TransferEventsIT {

  private static final String TOPIC = "transfer.events";
  private static final String RECEIVER = "TR540006400000000000002001";

  private final BankingEnvironment bank = BankingEnvironment.shared();

  @Test
  void ac38_completedTransferReachesTheTopicOnceAsPlainJson() throws IOException {
    var sender = bank.openAccount("1000.00");
    var id =
        bank.transfer
            .createTransfer(UUID.randomUUID().toString(), sender, RECEIVER, "100.00")
            .json("/transferId");

    var event = awaitOnlyEventOf(id);

    var outboxId =
        bank.transfer.query("SELECT id FROM outbox WHERE aggregateid = '%s'".formatted(id));
    assertThat(event.headers()).contains("eventType:TransferFinished", "id:" + outboxId.getFirst());
    assertMatchesContract(event.value());
    var json = JsonMapper.shared().readTree(event.value());
    assertThat(json.at("/transferId").asString()).isEqualTo(id);
    assertThat(json.at("/senderIban").asString()).isEqualTo(sender);
    assertThat(json.at("/amount").asString()).isEqualTo("100.00");
    assertThat(json.at("/outcome").asString()).isEqualTo("COMPLETED");
  }

  @Test
  void ac59_eventWrittenBeforeTheConnectorIsDeliveredToo() {
    awaitOnlyEventOf(bank.transferBeforeConnector);
  }

  @Test
  void topicHasThreePartitions() {
    awaitOnlyEventOf(bank.transferBeforeConnector);

    assertThat(bank.kafka.describe(TOPIC)).contains("PartitionCount: 3");
  }

  private BankingEnvironment.Event awaitOnlyEventOf(String transferId) {
    var events =
        await()
            .atMost(Duration.ofMinutes(1))
            .until(() -> eventsOf(transferId), found -> !found.isEmpty());
    assertThat(events).hasSize(1);
    return events.getFirst();
  }

  /** Olayın anahtarı havalenin kimliğidir. */
  private List<BankingEnvironment.Event> eventsOf(String transferId) {
    return bank.kafka.events(TOPIC).stream()
        .filter(event -> event.key().equals(transferId))
        .toList();
  }

  private static void assertMatchesContract(String value) throws IOException {
    var contract = Files.readString(Path.of("..", "contracts", "transfer-events.schema.json"));
    var schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(contract);
    assertThat(schema.validate(value, InputFormat.JSON)).as(value).isEmpty();
  }
}
