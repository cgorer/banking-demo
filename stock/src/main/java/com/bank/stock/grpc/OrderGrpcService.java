package com.bank.stock.grpc;

import com.bank.stock.domain.Iban;
import com.bank.stock.domain.Order;
import com.bank.stock.domain.OrderDecision;
import com.bank.stock.domain.Price;
import com.bank.stock.domain.StrictUuid;
import com.bank.stock.domain.Symbol;
import com.bank.stock.service.OrderService;
import com.bank.stock.v1.GetOrderRequest;
import com.bank.stock.v1.GetOrderResponse;
import com.bank.stock.v1.GetOrderResponse.NotFound;
import com.bank.stock.v1.OrderExecuted;
import com.bank.stock.v1.OrderRejection;
import com.bank.stock.v1.OrderServiceGrpc;
import com.bank.stock.v1.PlaceOrderRequest;
import com.bank.stock.v1.PlaceOrderResponse;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;
import org.springframework.grpc.server.service.GrpcService;

/**
 * Ret bir hata değil, cevaptır (SPEC 19.3.2). Fırlatılan istisnaları {@link GrpcErrorAdvice}
 * çevirir.
 */
@GrpcService
class OrderGrpcService extends OrderServiceGrpc.OrderServiceImplBase {

  private final OrderService service;

  OrderGrpcService(OrderService service) {
    this.service = service;
  }

  /**
   * Cevap vermeyen modda metot cevap yazmadan döner: thread boşa çıkar, çağrı çağıranın deadline'ı
   * dolana kadar açık kalır.
   */
  @Override
  public void placeOrder(PlaceOrderRequest request, StreamObserver<PlaceOrderResponse> response) {
    var order =
        parse(() ->
            new Order(
                StrictUuid.parse(request.getOrderId()),
                new Iban(request.getSenderIban()),
                new Symbol(request.getSymbol()),
                request.getQuantity(),
                Price.parse(request.getPrice())));

    service.place(order).ifPresent(decision -> answer(response, placed(decision)));
  }

  @Override
  public void getOrder(GetOrderRequest request, StreamObserver<GetOrderResponse> response) {
    var orderId = parse(() -> StrictUuid.parse(request.getOrderId()));

    answer(
        response,
        service
            .find(orderId)
            .map(OrderGrpcService::found)
            .orElseGet(() ->
                GetOrderResponse.newBuilder().setNotFound(NotFound.getDefaultInstance()).build()));
  }

  private static PlaceOrderResponse placed(OrderDecision decision) {
    var response = PlaceOrderResponse.newBuilder();
    return switch (decision) {
      case EXECUTED -> response.setExecuted(OrderExecuted.getDefaultInstance()).build();
      case REJECTED -> response.setRejection(OrderRejection.STOCK_REJECTED).build();
    };
  }

  private static GetOrderResponse found(OrderDecision decision) {
    var response = GetOrderResponse.newBuilder();
    return switch (decision) {
      case EXECUTED -> response.setExecuted(OrderExecuted.getDefaultInstance()).build();
      case REJECTED -> response.setRejection(OrderRejection.STOCK_REJECTED).build();
    };
  }

  private static <R> void answer(StreamObserver<R> response, R answer) {
    response.onNext(answer);
    response.onCompleted();
  }

  /** Yalnızca buradaki hata "geçersiz istek"tir; iş sırasında oluşan aynı tipte hata değildir. */
  private static <T> T parse(Supplier<T> field) {
    try {
      return field.get();
    } catch (IllegalArgumentException e) {
      throw new InvalidRequestException(e);
    }
  }
}
