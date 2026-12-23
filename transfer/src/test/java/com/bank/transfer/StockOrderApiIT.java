package com.bank.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Hisse emrinin kaydı ve sorgusu (SPEC-hisse 4.2). Workflow çalıştırılmaz. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "transfer.worker-enabled=false")
@Import(InfrastructureTestConfiguration.class)
class StockOrderApiIT {

  private static final String SENDER = "TR060006200000000000001001";
  private static final String VALID_BODY =
      "{\"senderIban\":\"TR060006200000000000001001\",\"symbol\":\"THYAO\",\"quantity\":2,\"price\":\"100.00\"}";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  private TransferClient orders;
  private final String key = UUID.randomUUID().toString();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM stock_order").update();
    jdbc.sql("DELETE FROM transfer").update();
    orders = new TransferClient(port);
  }

  @ParameterizedTest
  @CsvSource({
    "2, 100.00, 100.00, 200.00",
    "3, 33.35,  33.35,  100.05",
    "7, 0.1,    0.10,   0.70",
    "1, 5,      5.00,   5.00"
  })
  void newOrderIsAcceptedAsPendingWithItsTotal(
      long quantity, String requested, String price, String amount) {
    var response = orders.createStockOrder(key, SENDER, "THYAO", quantity, requested);

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.json("/senderIban")).isEqualTo(SENDER);
    assertThat(response.json("/symbol")).isEqualTo("THYAO");
    assertThat(response.json("/quantity")).isEqualTo(Long.toString(quantity));
    assertThat(response.json("/price")).isEqualTo(price);
    assertThat(response.json("/amount")).isEqualTo(amount);
    assertThat(response.json("/status")).isEqualTo("PENDING");
    assertThat(response.json("/attentionRequired")).isEqualTo("false");
    assertThat(jdbc.sql("SELECT amount::text FROM stock_order").query(String.class).single())
        .isEqualTo(amount);
  }

  /** Her satır, geçerli bir istekte yapılan tek bir değişikliktir. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "\"senderIban\":\"[^\"]+\",| ``",
        "TR060006200000000000001001| TR070006200000000000001001",
        "\"symbol\":\"THYAO\",| ``",
        "THYAO| thyao",
        "THYAO| TH",
        "\"quantity\":2,| ``",
        "\"quantity\":2| \"quantity\":0",
        "\"quantity\":2| \"quantity\":-1",
        "\"quantity\":2| \"quantity\":2.5",
        "\"quantity\":2| \"quantity\":2.0",
        "\"quantity\":2| \"quantity\":\"2\"",
        "\"quantity\":2| \"quantity\":9223372036854775808",
        "\"100.00\"| 100.00",
        "\"100.00\"| \"0\"",
        "\"100.00\"| \"-1.00\"",
        "\"100.00\"| \"100.001\"",
        ",\"price\":\"100.00\"| ``",
        "^.*$| not json"
      })
  void ac02_invalidOrderIsRejectedWithoutBeingStored(String part, String replacement) {
    var body = VALID_BODY.replaceFirst(part, replacement);
    assertThat(body).isNotEqualTo(VALID_BODY);

    assertRejectedWithoutRecord(orders.sendStockOrder(key, body));
  }

  /** Tutar veritabanına da sözleşmeye de sığmazdı. */
  @ParameterizedTest
  @CsvSource({"2, 99999999999999999.99", "9223372036854775807, 1.00"})
  void totalThatDoesNotFitIsRejectedWithoutBeingStored(long quantity, String price) {
    assertRejectedWithoutRecord(orders.createStockOrder(key, SENDER, "THYAO", quantity, price));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "")
  void ac02_missingIdempotencyKeyIsRejected(String invalidKey) {
    assertRejectedWithoutRecord(orders.sendStockOrder(invalidKey, VALID_BODY));
  }

  @Test
  void ac25_repeatedRequestReturnsTheFirstOrderWithItsCurrentStatus() {
    var first = orders.createStockOrder(key, SENDER, "THYAO", 2, "100.00");
    jdbc.sql("UPDATE stock_order SET status = 'REJECTED', failure_code = 'STOCK_REJECTED'")
        .update();

    var second = orders.createStockOrder(key, SENDER, "THYAO", 2, "100");

    assertThat(second.status()).isEqualTo(202);
    assertThat(second.json("/orderId")).isEqualTo(first.json("/orderId"));
    assertThat(second.json("/status")).isEqualTo("REJECTED");
    assertThat(second.json("/failureCode")).isEqualTo("STOCK_REJECTED");
    assertThat(count("stock_order")).isEqualTo(1);
  }

  @Test
  void ac26_concurrentRequestsWithTheSameKeyCreateOneOrder() throws Exception {
    Callable<TransferClient.Response> call =
        () -> orders.createStockOrder(key, SENDER, "THYAO", 2, "100.00");
    var orderIds = new HashSet<String>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList())) {
        assertThat(result.get().status()).isEqualTo(202);
        orderIds.add(result.get().json("/orderId"));
      }
    }
    assertThat(orderIds).hasSize(1);
    assertThat(count("stock_order")).isEqualTo(1);
  }

  /** Son satırda tutar aynıdır; içerik yine de farklıdır. */
  @ParameterizedTest
  @CsvSource({
    "TR330006100519786457841326, THYAO, 2, 100.00",
    SENDER + ", ASELS, 2, 100.00",
    SENDER + ", THYAO, 3, 100.00",
    SENDER + ", THYAO, 2, 100.01",
    SENDER + ", THYAO, 4, 50.00"
  })
  void ac27_sameKeyWithDifferentContentIsAConflict(
      String sender, String symbol, long quantity, String price) {
    var first = orders.createStockOrder(key, SENDER, "THYAO", 2, "100.00");

    var second = orders.createStockOrder(key, sender, symbol, quantity, price);

    assertThat(second.status()).isEqualTo(409);
    assertThat(second.json("/code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(orders.getStockOrder(first.json("/orderId")).body()).isEqualTo(first.body());
    assertThat(count("stock_order")).isEqualTo(1);
  }

  @Test
  void sameKeyStartsBothATransferAndAnOrder() {
    var transfer = orders.create(key, SENDER, "TR540006400000000000002001", "200.00");
    var order = orders.createStockOrder(key, SENDER, "THYAO", 2, "100.00");

    assertThat(transfer.status()).isEqualTo(202);
    assertThat(order.status()).isEqualTo(202);
    assertThat(order.json("/orderId")).isNotEqualTo(transfer.json("/transferId"));
    assertThat(count("transfer")).isEqualTo(1);
    assertThat(count("stock_order")).isEqualTo(1);
  }

  @Test
  void getReturnsTheCurrentStateOfTheOrder() {
    var orderId = orders.createStockOrder(key, SENDER, "THYAO", 2, "100.00").json("/orderId");
    jdbc.sql("UPDATE stock_order SET status = 'COMPLETED', attention_required = true").update();

    var response = orders.getStockOrder(orderId);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/orderId")).isEqualTo(orderId);
    assertThat(response.json("/status")).isEqualTo("COMPLETED");
    assertThat(response.json("/attentionRequired")).isEqualTo("true");
  }

  /** Havalenin kimliğiyle emir sorgulanamaz. */
  @Test
  void unknownOrderIsNotFound() {
    var transferId =
        orders.create(key, SENDER, "TR540006400000000000002001", "200.00").json("/transferId");

    for (var id : new String[] {UUID.randomUUID().toString(), transferId}) {
      var response = orders.getStockOrder(id);
      assertThat(response.status()).isEqualTo(404);
      assertThat(response.json("/code")).isEqualTo("STOCK_ORDER_NOT_FOUND");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1"})
  void malformedOrderIdIsRejected(String malformedId) {
    var response = orders.getStockOrder(malformedId);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  private void assertRejectedWithoutRecord(TransferClient.Response response) {
    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(count("stock_order")).isZero();
  }

  private int count(String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }
}
