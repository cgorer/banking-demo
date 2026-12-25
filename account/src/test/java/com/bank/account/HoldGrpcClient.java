package com.bank.account;

import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.HoldServiceGrpc.HoldServiceBlockingStub;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.ReleaseHoldRequest;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.ErrorInfo;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.MetadataUtils;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Servisi gerçek ağ üzerinden gRPC ile çağırır.
 *
 * <p>Sonuç, karşılaştırması kolay bir metindir: {@code PLACED}, ret kodu ({@code
 * INSUFFICIENT_FUNDS}) ya da hata ({@code NOT_FOUND HOLD_NOT_FOUND}). Ayrıntı taşımayan hatada kod
 * yerine açıklama görünür: {@code INTERNAL (Beklenmeyen hata)}.
 */
class HoldGrpcClient implements AutoCloseable {

  private static final Metadata.Key<String> LOG_ID =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);

  private final ManagedChannel channel;
  private final Metadata headers = new Metadata();

  HoldGrpcClient(int port) {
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

  String place(UUID transferId, String iban, String amount) {
    return place(transferId.toString(), iban, amount);
  }

  String place(String transferId, String iban, String amount) {
    var request =
        PlaceHoldRequest.newBuilder()
            .setTransferId(transferId)
            .setIban(iban)
            .setAmount(amount)
            .build();
    return resultOf(stub -> {
      var answer = stub.placeHold(request);
      return switch (answer.getResultCase()) {
        case PLACED -> "PLACED";
        case REJECTION -> answer.getRejection().name();
        case RESULT_NOT_SET -> "EMPTY";
      };
    });
  }

  String capture(UUID transferId) {
    return capture(transferId.toString());
  }

  String capture(String transferId) {
    var request = CaptureHoldRequest.newBuilder().setTransferId(transferId).build();
    return resultOf(stub -> stub.captureHold(request).hasCaptured() ? "CAPTURED" : "EMPTY");
  }

  String release(UUID transferId) {
    return release(transferId.toString());
  }

  String release(String transferId) {
    var request = ReleaseHoldRequest.newBuilder().setTransferId(transferId).build();
    return resultOf(stub -> stub.releaseHold(request).hasReleased() ? "RELEASED" : "EMPTY");
  }

  ManagedChannel channel() {
    return channel;
  }

  @Override
  public void close() {
    channel.shutdownNow();
  }

  private String resultOf(Function<HoldServiceBlockingStub, String> call) {
    var stub =
        HoldServiceGrpc.newBlockingStub(channel)
            .withDeadlineAfter(10, TimeUnit.SECONDS)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    try {
      return call.apply(stub);
    } catch (StatusRuntimeException e) {
      return describe(e);
    }
  }

  private static String describe(StatusRuntimeException error) {
    var status = error.getStatus();
    var details = StatusProto.fromThrowable(error).getDetailsList();
    if (details.isEmpty()) {
      return "%s (%s)".formatted(status.getCode(), status.getDescription());
    }
    try {
      var info = details.getFirst().unpack(ErrorInfo.class);
      if (!info.getDomain().equals("bank.account")) {
        throw new AssertionError("Beklenmeyen hata alanı: " + info.getDomain());
      }
      return status.getCode() + " " + info.getReason();
    } catch (InvalidProtocolBufferException e) {
      throw new AssertionError(e);
    }
  }
}
