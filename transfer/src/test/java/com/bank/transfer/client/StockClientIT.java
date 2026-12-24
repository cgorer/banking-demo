package com.bank.transfer.client;

import static io.grpc.Status.Code.FAILED_PRECONDITION;
import static io.grpc.Status.Code.NOT_FOUND;
import static io.grpc.Status.Code.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.stock.v1.GetOrderRequest;
import com.bank.stock.v1.GetOrderResponse;
import com.bank.stock.v1.OrderExecuted;
import com.bank.stock.v1.OrderRejection;
import com.bank.stock.v1.OrderServiceGrpc;
import com.bank.stock.v1.PlaceOrderRequest;
import com.bank.stock.v1.PlaceOrderResponse;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.StockPurchase;
import com.bank.transfer.domain.Symbol;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Hisse servisine giden istek ve cevabın anlamı. Hataların sınıfı {@link ParticipantGrpcIT}
 * içindedir.
 */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class StockClientIT {

  private static final StockPurchase PURCHASE =
      new StockPurchase(
          new Iban("TR060006200000000000001001"), new Symbol("THYAO"), 3L, Amount.parse("100"));

  private static final FakeGrpcServer SERVER = new FakeGrpcServer(new FakeOrders());

  private static volatile Object answer;
  private static volatile StatusRuntimeException failure;
  private static volatile boolean connectionBreaks;
  private static volatile Object received;

  @Autowired StockClient stock;

  private final UUID id = UUID.randomUUID();

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.stock.target", SERVER::target);
    registry.add("participants.connect-timeout", () -> "1s");
    for (var name : List.of("account", "fraud", "fast-gateway", "stock")) {
      registry.add("participants." + name + ".response-timeout", () -> "2s");
    }
  }

  @BeforeEach
  void answerNormally() {
    failure = null;
    connectionBreaks = false;
  }

  @AfterAll
  static void stop() {
    SERVER.close();
  }

  // --- Gönderim ---

  @Test
  void executedOrderIsSuccessAndTheRequestCarriesThePurchase() {
    answer =
        PlaceOrderResponse.newBuilder().setExecuted(OrderExecuted.getDefaultInstance()).build();

    assertThat(stock.place(id, PURCHASE)).isEqualTo(new Success());

    assertThat(received)
        .isEqualTo(
            PlaceOrderRequest.newBuilder()
                .setOrderId(id.toString())
                .setSenderIban("TR060006200000000000001001")
                .setSymbol("THYAO")
                .setQuantity(3)
                .setPrice("100.00")
                .build());
  }

  @ParameterizedTest
  @EnumSource(value = OrderRejection.class, names = "STOCK_REJECTED")
  void rejectionKeepsItsCode(OrderRejection rejection) {
    answer = PlaceOrderResponse.newBuilder().setRejection(rejection).build();
    assertThat(stock.place(id, PURCHASE)).isEqualTo(new Rejected(422, rejection.name()));

    answer = GetOrderResponse.newBuilder().setRejection(rejection).build();
    assertThat(stock.query(id)).isEqualTo(new DecisionLookup.Rejected(rejection.name()));
  }

  @Test
  void placedOrderWithoutAKnownResultIsUnknown() {
    for (var unclear :
        List.of(
            PlaceOrderResponse.newBuilder(),
            PlaceOrderResponse.newBuilder()
                .setRejection(OrderRejection.ORDER_REJECTION_UNSPECIFIED),
            PlaceOrderResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();
      assertThat(stock.place(id, PURCHASE)).isInstanceOf(Unknown.class);
    }
  }

  /** Temporal geçmişindeki sayılar REST'tekilerle aynı kalır (SPEC 19.3.6). */
  @Test
  void refusalOfTheServiceKeepsItsCode() {
    failure = FakeGrpcServer.error(FAILED_PRECONDITION, "bank.stock", "IDEMPOTENCY_CONFLICT");
    assertThat(stock.place(id, PURCHASE)).isEqualTo(new Rejected(409, "IDEMPOTENCY_CONFLICT"));

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.stock", "TEMPORARILY_UNAVAILABLE");
    assertThat(stock.place(id, PURCHASE)).isInstanceOf(NotProcessed.class);
  }

  /** Vazgeçme ve release, {@code TransferWorkflowTest} içindedir. */
  @Test
  void closedServiceIsNotAnUncertainOrder() {
    SERVER.stop();
    try {
      // Önce sorgu: istemci bağlantının koptuğunu onunla öğrenir. Hemen emir gitseydi kopan
      // bağlantıya yazılıp belirsiz sayılabilirdi.
      assertThat(stock.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
      assertThat(stock.place(id, PURCHASE)).isInstanceOf(NotProcessed.class);
    } finally {
      SERVER.start();
    }
  }

  // --- Sorgu ---

  @Test
  void storedExecutionIsFoundByTheOrderId() {
    answer = GetOrderResponse.newBuilder().setExecuted(OrderExecuted.getDefaultInstance()).build();

    assertThat(stock.query(id)).isEqualTo(new DecisionLookup.Accepted());
    assertThat(received).isEqualTo(GetOrderRequest.newBuilder().setOrderId(id.toString()).build());
  }

  @Test
  void onlyTheAnswerItselfSaysThatTheOrderIsNotRecorded() {
    answer =
        GetOrderResponse.newBuilder()
            .setNotFound(GetOrderResponse.NotFound.getDefaultInstance())
            .build();
    assertThat(stock.query(id)).isEqualTo(new DecisionLookup.NotFound());

    failure = FakeGrpcServer.error(NOT_FOUND, "bank.stock", "ORDER_NOT_FOUND");
    assertThat(stock.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
  }

  @Test
  void queryWithoutAClearDecisionIsNoAnswer() {
    for (var unclear :
        List.of(
            GetOrderResponse.newBuilder(),
            GetOrderResponse.newBuilder().setRejection(OrderRejection.ORDER_REJECTION_UNSPECIFIED),
            GetOrderResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();
      assertThat(stock.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
    }

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.stock", "TEMPORARILY_UNAVAILABLE");
    assertThat(stock.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);

    connectionBreaks = true;
    assertThat(stock.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
  }

  private static final class FakeOrders extends OrderServiceGrpc.OrderServiceImplBase {
    @Override
    public void placeOrder(PlaceOrderRequest request, StreamObserver<PlaceOrderResponse> response) {
      respond(request, response);
    }

    @Override
    public void getOrder(GetOrderRequest request, StreamObserver<GetOrderResponse> response) {
      respond(request, response);
    }

    @SuppressWarnings("unchecked") // Her test, çağırdığı işlemin cevabını ayarlar.
    private static <R> void respond(Object request, StreamObserver<R> response) {
      received = request;
      if (connectionBreaks) {
        SERVER.breakConnections(true);
        return;
      }
      if (failure != null) {
        response.onError(failure);
        return;
      }
      response.onNext((R) answer);
      response.onCompleted();
    }
  }
}
