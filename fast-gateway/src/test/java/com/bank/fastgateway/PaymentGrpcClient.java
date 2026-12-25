package com.bank.fastgateway;

import com.bank.fastgateway.v1.GetPaymentRequest;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.PaymentServiceGrpc.PaymentServiceBlockingStub;
import com.bank.fastgateway.v1.SendPaymentRequest;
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
 * <p>Sonuç, karşılaştırması kolay bir metindir: {@code ACCEPTED}, {@code NOT_FOUND}, ret kodu ya da
 * hata ({@code UNAVAILABLE TEMPORARILY_UNAVAILABLE}). Ayrıntı taşımayan hatada kod yerine açıklama
 * görünür: {@code INTERNAL (Beklenmeyen hata)}.
 */
class PaymentGrpcClient implements AutoCloseable {

  private static final String SENDER = "TR060006200000000000001001";

  static final String NO_ANSWER = "DEADLINE_EXCEEDED";

  private static final Metadata.Key<String> LOG_ID =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);

  private final ManagedChannel channel;
  private final Metadata headers = new Metadata();

  PaymentGrpcClient(int port) {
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

  String pay(UUID transferId, String receiverIban, String amount) {
    return pay(transferId.toString(), SENDER, receiverIban, amount);
  }

  String pay(String transferId, String senderIban, String receiverIban, String amount) {
    return pay(transferId, senderIban, receiverIban, amount, Duration.ofSeconds(10));
  }

  /** Orchestrator gibi, {@code patience} dolunca vazgeçer. */
  String payWithin(Duration patience, UUID transferId, String receiverIban) {
    return pay(transferId.toString(), SENDER, receiverIban, "100.00", patience);
  }

  private String pay(
      String transferId, String senderIban, String receiverIban, String amount, Duration patience) {
    var request =
        SendPaymentRequest.newBuilder()
            .setTransferId(transferId)
            .setSenderIban(senderIban)
            .setReceiverIban(receiverIban)
            .setAmount(amount)
            .build();
    return resultOf(
        patience,
        stub -> {
          var answer = stub.sendPayment(request);
          return switch (answer.getResultCase()) {
            case ACCEPTED -> "ACCEPTED";
            case REJECTION -> answer.getRejection().name();
            case RESULT_NOT_SET -> "EMPTY";
          };
        });
  }

  String find(UUID transferId) {
    return find(transferId.toString());
  }

  String find(String transferId) {
    var request = GetPaymentRequest.newBuilder().setTransferId(transferId).build();
    return resultOf(
        Duration.ofSeconds(10),
        stub -> {
          var answer = stub.getPayment(request);
          return switch (answer.getResultCase()) {
            case ACCEPTED -> "ACCEPTED";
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

  private String resultOf(Duration patience, Function<PaymentServiceBlockingStub, String> call) {
    var stub =
        PaymentServiceGrpc.newBlockingStub(channel)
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
      if (!info.getDomain().equals("bank.fastgateway")) {
        throw new AssertionError("Beklenmeyen hata alanı: " + info.getDomain());
      }
      return status.getCode() + " " + info.getReason();
    } catch (InvalidProtocolBufferException e) {
      throw new AssertionError(e);
    }
  }
}
