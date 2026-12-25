package com.bank.stock;

import com.bank.stock.v1.GetOrderRequest;
import com.bank.stock.v1.OrderServiceGrpc;
import com.bank.stock.v1.OrderServiceGrpc.OrderServiceBlockingStub;
import com.bank.stock.v1.PlaceOrderRequest;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.ErrorInfo;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.MetadataUtils;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Servisi gerçek ağ üzerinden gRPC ile çağırır.
 *
 * <p>Sonuç, karşılaştırması kolay bir metindir: {@code EXECUTED}, {@code NOT_FOUND}, ret kodu ya da
 * hata ({@code UNAVAILABLE TEMPORARILY_UNAVAILABLE}). Ayrıntı taşımayan hatada kod yerine açıklama
 * görünür: {@code INTERNAL (Beklenmeyen hata)}.
 */
class OrderGrpcClient implements AutoCloseable {

  static final String SENDER = "TR060006200000000000001001";

  static final String NO_ANSWER = "DEADLINE_EXCEEDED";

  private static final Metadata.Key<String> LOG_ID =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);

  private final ManagedChannel channel;
  private final Metadata headers = new Metadata();

  OrderGrpcClient(int port) {
    channel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
  }

  /** Bundan sonraki çağrılar bu izin parçasıdır. */
  void sendTrace(String traceparent) {
    headers.put(Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER), traceparent);
  }

  /** Bundan sonraki çağrılar log için bu kimliği taşır. */
  void sendLogId(String logId) {
    headers.discardAll(LOG_ID);
    headers.put(LOG_ID, logId);
  }

  /** Bir adet alır. */
  String place(UUID orderId, String symbol, String price) {
    return place(orderId.toString(), SENDER, symbol, 1, price);
  }

  /** Orchestrator gibi, {@code patience} dolunca vazgeçer. */
  String placeWithin(Duration patience, UUID orderId, String symbol) {
    return place(orderId.toString(), SENDER, symbol, 1, "100.00", patience);
  }

  String place(String orderId, String senderIban, String symbol, long quantity, String price) {
    return place(orderId, senderIban, symbol, quantity, price, Duration.ofSeconds(10));
  }

  private String place(
      String orderId,
      String senderIban,
      String symbol,
      long quantity,
      String price,
      Duration patience) {
    var request =
        PlaceOrderRequest.newBuilder()
            .setOrderId(orderId)
            .setSenderIban(senderIban)
            .setSymbol(symbol)
            .setQuantity(quantity)
            .setPrice(price)
            .build();
    return resultOf(
        patience,
        stub -> {
          var answer = stub.placeOrder(request);
          return switch (answer.getResultCase()) {
            case EXECUTED -> "EXECUTED";
            case REJECTION -> answer.getRejection().name();
            case RESULT_NOT_SET -> "EMPTY";
          };
        });
  }

  String find(UUID orderId) {
    return find(orderId.toString());
  }

  String find(String orderId) {
    var request = GetOrderRequest.newBuilder().setOrderId(orderId).build();
    return resultOf(
        Duration.ofSeconds(10),
        stub -> {
          var answer = stub.getOrder(request);
          return switch (answer.getResultCase()) {
            case EXECUTED -> "EXECUTED";
            case REJECTION -> answer.getRejection().name();
            case NOT_FOUND -> "NOT_FOUND";
            case RESULT_NOT_SET -> "EMPTY";
          };
        });
  }

  ManagedChannel channel() {
    return channel;
  }

  @Override
  public void close() {
    channel.shutdownNow();
  }

  private String resultOf(Duration patience, Function<OrderServiceBlockingStub, String> call) {
    var stub =
        OrderServiceGrpc.newBlockingStub(channel)
            .withDeadlineAfter(patience.toMillis(), TimeUnit.MILLISECONDS)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    try {
      return call.apply(stub);
    } catch (StatusRuntimeException e) {
      return describe(e);
    }
  }

  private static String describe(StatusRuntimeException error) {
    var status = error.getStatus();
    if (status.getCode().name().equals(NO_ANSWER)) {
      return NO_ANSWER;
    }
    var details = StatusProto.fromThrowable(error).getDetailsList();
    if (details.isEmpty()) {
      return "%s (%s)".formatted(status.getCode(), status.getDescription());
    }
    try {
      var info = details.getFirst().unpack(ErrorInfo.class);
      if (!info.getDomain().equals("bank.stock")) {
        throw new AssertionError("Beklenmeyen hata alanı: " + info.getDomain());
      }
      return status.getCode() + " " + info.getReason();
    } catch (InvalidProtocolBufferException e) {
      throw new AssertionError(e);
    }
  }
}
