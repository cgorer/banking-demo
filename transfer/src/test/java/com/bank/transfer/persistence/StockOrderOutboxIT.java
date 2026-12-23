package com.bank.transfer.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transfer.InfrastructureTestConfiguration;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.domain.Symbol;
import com.bank.transfer.domain.TransferStatus;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Hisse emrinin sonucu ile olayı birlikte yazılır (SPEC-hisse 4.4). */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "transfer.worker-enabled=false")
@Import(InfrastructureTestConfiguration.class)
class StockOrderOutboxIT {

  @Autowired StockOrderRepository orders;
  @Autowired JdbcClient jdbc;

  private final UUID id = UUID.randomUUID();

  private record Event(String aggregateType, String type, String payload) {

    JsonNode json() {
      return JsonMapper.shared().readTree(payload);
    }
  }

  @BeforeEach
  void savePendingOrder() {
    var purchase =
        new StockPurchase(
            new Iban("TR060006200000000000001001"),
            new Symbol("THYAO"),
            3L,
            Amount.parse("123.45"));
    orders.saveIfKeyIsNew(new IdempotencyKey(id.toString()), id, purchase);
  }

  @Test
  void completedOrderLeavesAnEventThatMatchesTheContract() throws IOException {
    orders.complete(id);

    assertThat(statusOf(id)).isEqualTo(TransferStatus.COMPLETED);
    var event = onlyEvent();
    assertThat(event.aggregateType()).isEqualTo("stock-order");
    assertThat(event.type()).isEqualTo("StockOrderFinished");
    assertMatchesContract(event);
    var json = event.json();
    assertThat(json.at("/orderId").asString()).isEqualTo(id.toString());
    assertThat(json.at("/senderIban").asString()).isEqualTo("TR060006200000000000001001");
    assertThat(json.at("/symbol").asString()).isEqualTo("THYAO");
    assertThat(json.at("/quantity").asInt()).isEqualTo(3);
    assertThat(json.at("/price").asString()).isEqualTo("123.45");
    assertThat(json.at("/amount").asString()).isEqualTo("370.35");
    assertThat(json.at("/outcome").asString()).isEqualTo("COMPLETED");
    assertThat(json.at("/failureCode").isNull()).isTrue();
  }

  @ParameterizedTest
  @EnumSource(
      names = {
        "INSUFFICIENT_FUNDS",
        "ACCOUNT_NOT_FOUND",
        "ACCOUNT_UNAVAILABLE",
        "STOCK_REJECTED",
        "STOCK_UNAVAILABLE",
        "INTERNAL_ERROR"
      })
  void everyFailureCodeOfAnOrderIsInTheContract(FailureCode code) throws IOException {
    orders.reject(id, code);

    var event = onlyEvent();
    assertMatchesContract(event);
    assertThat(event.json().at("/outcome").asString()).isEqualTo("REJECTED");
    assertThat(event.json().at("/failureCode").asString()).isEqualTo(code.name());
  }

  @Test
  void failedOrderLeavesAnEventToo() throws IOException {
    orders.fail(id, FailureCode.STOCK_UNAVAILABLE);

    assertMatchesContract(onlyEvent());
    assertThat(onlyEvent().json().at("/outcome").asString()).isEqualTo("FAILED");
  }

  @Test
  void statusStaysPendingWhenTheEventCannotBeWritten() {
    jdbc.sql("ALTER TABLE outbox ADD CONSTRAINT refuse_all CHECK (false) NOT VALID").update();
    try {
      assertRefused(() -> orders.complete(id));
      assertRefused(() -> orders.reject(id, FailureCode.STOCK_REJECTED));
      assertRefused(() -> orders.fail(id, FailureCode.INTERNAL_ERROR));
    } finally {
      jdbc.sql("ALTER TABLE outbox DROP CONSTRAINT refuse_all").update();
    }
    assertThat(events()).isEmpty();
  }

  /** Activity, kaydı yazdıktan sonra cevabı Temporal'a ulaşmadan ölürse yeniden çalışır. */
  @Test
  void repeatedOutcomeLeavesASingleUnchangedEvent() {
    orders.complete(id);
    var first = onlyEvent();

    orders.complete(id);

    assertThat(onlyEvent()).isEqualTo(first);
  }

  private void assertRefused(Runnable outcome) {
    assertThatThrownBy(outcome::run).isInstanceOf(DataIntegrityViolationException.class);
    assertThat(statusOf(id)).isEqualTo(TransferStatus.PENDING);
  }

  private static void assertMatchesContract(Event event) throws IOException {
    var contract = Files.readString(Path.of("..", "contracts", "stock-order-events.schema.json"));
    var schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(contract);
    assertThat(schema.validate(event.payload(), InputFormat.JSON)).as(event.payload()).isEmpty();
  }

  private Event onlyEvent() {
    assertThat(events()).hasSize(1);
    return events().getFirst();
  }

  private List<Event> events() {
    return jdbc.sql("SELECT aggregatetype, type, payload::text FROM outbox WHERE aggregateid = :id")
        .param("id", id.toString())
        .query((row, number) -> new Event(row.getString(1), row.getString(2), row.getString(3)))
        .list();
  }

  private TransferStatus statusOf(UUID orderId) {
    return orders.find(orderId).orElseThrow().status();
  }
}
