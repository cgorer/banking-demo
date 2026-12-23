package com.bank.stock;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Simülatörün ayarı: hangi hisseye, kaç emir boyunca (SPEC 7). Ayar REST, emir gRPC iledir. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class BehaviorIT {

  private static final String SYMBOL = "THYAO";
  private static final String OTHER_SYMBOL = "ASELS";

  private static final String REJECTED = "STOCK_REJECTED";

  @LocalServerPort int httpPort;
  @LocalGrpcServerPort int grpcPort;
  @Autowired JdbcClient jdbc;

  private StockClient stock;
  private OrderGrpcClient orders;
  private final UUID orderId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    stock = new StockClient(httpPort);
    orders = new OrderGrpcClient(grpcPort);
  }

  @AfterEach
  void disconnect() {
    orders.close();
  }

  @Test
  void behaviorAppliesOnlyToItsSymbol() {
    stock.setMode(OTHER_SYMBOL, "REJECT");

    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
  }

  @Test
  void behaviorRequiresAValidSymbol() {
    var response = stock.setMode("thyao", "REJECT");

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"mode\":\"NOPE\"}",
        "{\"mode\":1}",
        "{\"mode\":\"REJECT\",\"times\":0}",
        "{\"mode\":\"REJECT\",\"times\":-1}",
        "{\"mode\":\"REJECT\",\"times\":1.5}",
        "{\"mode\":\"REJECT\",\"times\":\"x\"}"
      })
  void invalidBehaviorIsRejectedAndNotApplied(String body) {
    assertThat(stock.setBehavior(SYMBOL, body).status()).isEqualTo(400);

    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
  }

  @ParameterizedTest
  @CsvSource({"REJECT, STOCK_REJECTED", "UNAVAILABLE, UNAVAILABLE TEMPORARILY_UNAVAILABLE"})
  void modeReturnsToAcceptAfterTheGivenNumberOfOrders(String mode, String answer) {
    stock.setMode(SYMBOL, mode, 2);

    assertThat(placeNew()).isEqualTo(answer);
    assertThat(placeNew()).isEqualTo(answer);
    assertThat(placeNew()).isEqualTo("EXECUTED");
  }

  @Test
  void repeatedAndConflictingOrdersDoNotUseUpTheMode() {
    orders.place(orderId, SYMBOL, "100.00");
    stock.setMode(SYMBOL, "REJECT", 1);

    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
    assertThat(orders.place(orderId, SYMBOL, "100.01"))
        .isEqualTo("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");

    assertThat(placeNew()).isEqualTo(REJECTED);
  }

  @Test
  void settingTheModeAgainRestartsTheCount() {
    stock.setMode(SYMBOL, "REJECT", 1);
    placeNew();
    stock.setMode(SYMBOL, "REJECT", 1);

    assertThat(placeNew()).isEqualTo(REJECTED);
    assertThat(placeNew()).isEqualTo("EXECUTED");
  }

  @Test
  void concurrentOrdersUseTheModeExactlyTheGivenNumberOfTimes() throws Exception {
    stock.setMode(SYMBOL, "REJECT", 7);

    var answers = concurrently(20, this::placeNew);

    assertThat(answers).filteredOn(REJECTED::equals).hasSize(7);
    assertThat(answers).filteredOn("EXECUTED"::equals).hasSize(13);
  }

  @Test
  void concurrentCopiesOfOneOrderUseTheModeOnce() throws Exception {
    stock.setMode(SYMBOL, "REJECT", 2);

    var answers = concurrently(20, () -> orders.place(orderId, SYMBOL, "100.00"));

    assertThat(answers).containsOnly(REJECTED);
    assertThat(placeNew()).isEqualTo(REJECTED);
    assertThat(placeNew()).isEqualTo("EXECUTED");
  }

  private String placeNew() {
    return orders.place(UUID.randomUUID(), SYMBOL, "100.00");
  }

  private static List<String> concurrently(int count, Callable<String> call) throws Exception {
    var answers = new ArrayList<String>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(Collections.nCopies(count, call))) {
        answers.add(result.get());
      }
    }
    return answers;
  }
}
