package com.bank.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.grpc.reflection.v1.ServerReflectionGrpc;
import io.grpc.reflection.v1.ServerReflectionRequest;
import io.grpc.reflection.v1.ServerReflectionResponse;
import io.grpc.reflection.v1.ServiceResponse;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Emir ve sorgunun gRPC kanalı. Simülatör ayarı REST'ten verilir. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class OrderGrpcIT {

  private static final String SYMBOL = "THYAO";
  private static final String OTHER_SYMBOL = "ASELS";
  private static final String OTHER_SENDER = "TR760006200000000000001002";
  private static final String VALID_ID = "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34";

  private static final Duration PATIENCE = Duration.ofMillis(500);

  @LocalGrpcServerPort int grpcPort;
  @LocalServerPort int httpPort;
  @Autowired JdbcClient jdbc;
  @Autowired JdbcConnectionDetails database;

  private OrderGrpcClient orders;
  private StockClient rest;
  private final UUID orderId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM behavior").update();
    orders = new OrderGrpcClient(grpcPort);
    rest = new StockClient(httpPort);
  }

  @AfterEach
  void disconnect() {
    orders.close();
  }

  // --- Karar ---

  @Test
  void orderIsExecutedByDefaultAndFoundLater() {
    assertThat(orders.find(orderId)).isEqualTo("NOT_FOUND");
    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
    assertThat(orders.find(orderId)).isEqualTo("EXECUTED");
  }

  @ParameterizedTest
  @CsvSource({
    "REJECT, ACCEPT,      STOCK_REJECTED",
    "REJECT, UNAVAILABLE, STOCK_REJECTED",
    "ACCEPT, REJECT,      EXECUTED",
    "ACCEPT, UNAVAILABLE, EXECUTED"
  })
  void ac28_ac29_decisionIsRepeatedWhateverTheModeBecomes(
      String mode, String laterMode, String decision) {
    rest.setMode(SYMBOL, mode);
    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo(decision);
    rest.setMode(SYMBOL, laterMode);

    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo(decision);
    assertThat(orders.find(orderId)).isEqualTo(decision);
    assertThat(savedOrders()).isEqualTo(1);
  }

  @Test
  void ac28_concurrentCopiesStoreOneOrder() throws Exception {
    var calls =
        Collections.<Callable<String>>nCopies(20, () -> orders.place(orderId, SYMBOL, "100.00"));
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : executor.invokeAll(calls)) {
        assertThat(result.get()).isEqualTo("EXECUTED");
      }
    }
    assertThat(savedOrders()).isEqualTo(1);
  }

  // --- Cevap vermeyen modlar ---

  @ParameterizedTest
  @CsvSource({"ACCEPT_NO_RESPONSE, EXECUTED", "DROP_NO_RESPONSE, NOT_FOUND"})
  void ac14_ac15_queryTellsWhatHappenedToTheUnansweredOrder(String mode, String found) {
    rest.setMode(SYMBOL, mode, 1);

    assertThat(orders.placeWithin(PATIENCE, orderId, SYMBOL)).isEqualTo(OrderGrpcClient.NO_ANSWER);

    assertThat(orders.find(orderId)).isEqualTo(found);
    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
  }

  @Test
  void unansweredOrdersHoldNoThread() throws Exception {
    rest.setMode(SYMBOL, "ACCEPT_NO_RESPONSE");
    var ids = new ArrayList<UUID>();
    var pending = new ArrayList<Future<String>>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var i = 0; i < 50; i++) {
        var id = UUID.randomUUID();
        ids.add(id);
        pending.add(executor.submit(() -> orders.placeWithin(Duration.ofSeconds(5), id, SYMBOL)));
      }
      await()
          .atMost(Duration.ofSeconds(4))
          .untilAsserted(() -> {
            assertThat(ids).allSatisfy(id -> assertThat(saved(id)).isEqualTo(1));
            assertThat(threadsInsideTheService()).isEmpty();
          });

      assertThat(pending).as("çağrılar hâlâ cevap bekliyor").noneMatch(Future::isDone);
    }
  }

  /** Ayrı bir uygulama açar; bekleyen çağrı varken kapatır. */
  @Test
  void pendingOrderDoesNotDelayShutdown() throws Exception {
    var application =
        new SpringApplicationBuilder(StockApplication.class)
            .run(
                "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword());
    var port =
        application.getEnvironment().getRequiredProperty("local.grpc.server.port", Integer.class);
    try (application;
        var other = new OrderGrpcClient(port);
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      rest.setMode(SYMBOL, "ACCEPT_NO_RESPONSE");
      var pending =
          executor.submit(() -> other.placeWithin(Duration.ofSeconds(20), orderId, SYMBOL));
      await().atMost(Duration.ofSeconds(5)).until(() -> saved(orderId) == 1);

      var startedAt = System.nanoTime();
      application.close();

      assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(5));
      // Servisin bilinçli hatası gibi görünmemeli; çağıran sonucu belirsiz saymalı.
      assertThat(pending.get(5, TimeUnit.SECONDS)).matches("(CANCELLED|UNAVAILABLE) \\(.*\\)");
    }
  }

  // --- Hatalar (SPEC 19.3.2) ---

  @Test
  void unavailableModeLeavesNoRecord() {
    rest.setMode(SYMBOL, "UNAVAILABLE", 1);

    assertThat(orders.place(orderId, SYMBOL, "100.00"))
        .isEqualTo("UNAVAILABLE TEMPORARILY_UNAVAILABLE");
    assertThat(orders.find(orderId)).isEqualTo("NOT_FOUND");
    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
  }

  @Test
  void differentContentForTheSameOrderIsAConflict() {
    orders.place(orderId, SYMBOL, "100.00");

    var id = orderId.toString();
    var sender = OrderGrpcClient.SENDER;
    assertThat(
            List.of(
                orders.place(id, OTHER_SENDER, SYMBOL, 1, "100.00"),
                orders.place(id, sender, OTHER_SYMBOL, 1, "100.00"),
                orders.place(id, sender, SYMBOL, 2, "100.00"),
                orders.place(id, sender, SYMBOL, 1, "100.01")))
        .containsOnly("FAILED_PRECONDITION IDEMPOTENCY_CONFLICT");
    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
  }

  @ParameterizedTest
  @CsvSource({
    "'',                               TR060006200000000000001001, THYAO,   1,  100.00",
    "1-1-1-1-1,                        TR060006200000000000001001, THYAO,   1,  100.00",
    "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34, TR060006200000000000001001, THYAO,   1,  100.00",
    VALID_ID + ", '',                         THYAO,   1,  100.00",
    VALID_ID + ", TR070006200000000000001001, THYAO,   1,  100.00",
    VALID_ID + ", TR060006200000000000001001, '',      1,  100.00",
    VALID_ID + ", TR060006200000000000001001, TH,      1,  100.00",
    VALID_ID + ", TR060006200000000000001001, THYAOXX, 1,  100.00",
    VALID_ID + ", TR060006200000000000001001, thyao,   1,  100.00",
    VALID_ID + ", TR060006200000000000001001, THYAO,   0,  100.00",
    VALID_ID + ", TR060006200000000000001001, THYAO,   -1, 100.00",
    VALID_ID + ", TR060006200000000000001001, THYAO,   1,  ''",
    VALID_ID + ", TR060006200000000000001001, THYAO,   1,  0.00",
    VALID_ID + ", TR060006200000000000001001, THYAO,   1,  -1.00",
    VALID_ID + ", TR060006200000000000001001, THYAO,   1,  100.001",
    VALID_ID + ", TR060006200000000000001001, THYAO,   1,  100"
  })
  void invalidOrderIsRejectedWithoutBeingStored(
      String id, String sender, String symbol, long quantity, String price) {
    var before = savedOrders();

    assertThat(orders.place(id, sender, symbol, quantity, price))
        .isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
    assertThat(savedOrders()).isEqualTo(before);
  }

  /** "Kayıtlı değil" cevabı emrin yeniden gönderilmesine yol açar; bozuk kimlik onu almamalı. */
  @ParameterizedTest
  @ValueSource(strings = {"", "42", "1-1-1-1-1"})
  void malformedOrderIdCannotBeQueried(String malformedId) {
    assertThat(orders.find(malformedId)).isEqualTo("INVALID_ARGUMENT INVALID_REQUEST");
  }

  /** Ayrıntısız hatayı çağıran belirsiz sayar; iç bilgi yalnızca loga yazılır. */
  @Test
  void unexpectedErrorIsInternalAndLeaksNothing() {
    for (var call : allCalls()) {
      assertThat(withoutTheOrderTable(call)).isEqualTo("INTERNAL (Beklenmeyen hata)");
    }
  }

  // --- Loglardaki emir kimliği ---

  @Test
  void errorLogCarriesTheOrderIdOfTheCall(CapturedOutput output) {
    orders.sendLogId(orderId.toString());

    allCalls().forEach(this::withoutTheOrderTable);

    assertThat(errorLines(output))
        .hasSize(2)
        .allSatisfy(line -> assertThat(line).contains("[" + orderId + "]"));
  }

  /** gRPC thread'leri yeniden kullanır; cevapsız kalan çağrının kimliği de geride kalmamalı. */
  @Test
  void callWithoutAnIdNeverShowsTheIdOfAnEarlierCall(CapturedOutput output) {
    orders.sendLogId(orderId.toString());
    rest.setMode(SYMBOL, "DROP_NO_RESPONSE", 1);
    orders.placeWithin(PATIENCE, orderId, SYMBOL);
    for (var i = 0; i < 20; i++) {
      orders.place(orderId, SYMBOL, "100.00");
    }

    try (var other = new OrderGrpcClient(grpcPort)) {
      withoutTheOrderTable(() -> other.find(UUID.randomUUID()));
    }

    assertThat(errorLines(output))
        .singleElement()
        .asString()
        .contains("[-]")
        .doesNotContain(orderId.toString());
  }

  @Test
  void unreadableLogIdIsNeitherLoggedNorAffectsTheAnswer(CapturedOutput output) {
    orders.sendLogId("sahte-kimlik");

    assertThat(orders.place(orderId, SYMBOL, "100.00")).isEqualTo("EXECUTED");
    assertThat(output).contains(orderId.toString()).doesNotContain("sahte-kimlik");
  }

  // --- Reflection ---

  @Test
  void reflectionListsTheService() throws Exception {
    var answer = new CompletableFuture<ServerReflectionResponse>();
    var requests =
        ServerReflectionGrpc.newStub(orders.channel())
            .serverReflectionInfo(
                new StreamObserver<>() {
                  @Override
                  public void onNext(ServerReflectionResponse response) {
                    answer.complete(response);
                  }

                  @Override
                  public void onError(Throwable error) {
                    answer.completeExceptionally(error);
                  }

                  @Override
                  public void onCompleted() {}
                });
    requests.onNext(ServerReflectionRequest.newBuilder().setListServices("").build());

    assertThat(answer.get(10, TimeUnit.SECONDS).getListServicesResponse().getServiceList())
        .extracting(ServiceResponse::getName)
        .contains("bank.stock.v1.OrderService");
    requests.onCompleted();
  }

  // --- Yardımcılar ---

  private List<Supplier<String>> allCalls() {
    return List.of(() -> orders.place(orderId, SYMBOL, "100.00"), () -> orders.find(orderId));
  }

  private String withoutTheOrderTable(Supplier<String> call) {
    jdbc.sql("ALTER TABLE stock_order RENAME TO stock_order_away").update();
    try {
      return call.get();
    } finally {
      jdbc.sql("ALTER TABLE stock_order_away RENAME TO stock_order").update();
    }
  }

  private static List<String> errorLines(CapturedOutput output) {
    return output.getOut().lines().filter(line -> line.contains("Beklenmeyen hata")).toList();
  }

  private static List<Thread> threadsInsideTheService() {
    return Thread.getAllStackTraces().entrySet().stream()
        .filter(thread ->
            List.of(thread.getValue()).stream()
                .anyMatch(frame -> frame.getClassName().endsWith("OrderGrpcService")))
        .map(Map.Entry::getKey)
        .toList();
  }

  private int saved(UUID id) {
    return jdbc.sql("SELECT count(*) FROM stock_order WHERE order_id = ?")
        .param(id)
        .query(Integer.class)
        .single();
  }

  private int savedOrders() {
    return saved(orderId) + saved(UUID.fromString(VALID_ID));
  }
}
