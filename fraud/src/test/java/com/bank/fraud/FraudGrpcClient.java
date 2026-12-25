package com.bank.fraud;

import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.CheckTransferResponse.Rejection;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.ErrorInfo;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.MetadataUtils;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Servisi gerçek ağ üzerinden gRPC ile çağırır. */
class FraudGrpcClient implements AutoCloseable {

  static final CheckTransferResponse APPROVED =
      CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build();

  private static final Metadata.Key<String> LOG_ID =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);

  private static final Metadata.Key<String> TRACE =
      Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER);

  private final ManagedChannel channel;

  FraudGrpcClient(int port) {
    channel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
  }

  static CheckTransferResponse rejected(Rejection rejection) {
    return CheckTransferResponse.newBuilder().setRejection(rejection).build();
  }

  CheckTransferResponse check(UUID transferId, String receiverIban, String amount) {
    return check(transferId.toString(), receiverIban, amount);
  }

  CheckTransferResponse check(String transferId, String receiverIban, String amount) {
    return check(new Metadata(), transferId, receiverIban, amount);
  }

  /** Çağıranın log için gönderdiği kimlikle; mesajdaki kimlikten bağımsızdır. */
  CheckTransferResponse checkWithLogId(String logId, UUID transferId, String iban, String amount) {
    var headers = new Metadata();
    headers.put(LOG_ID, logId);
    return check(headers, transferId.toString(), iban, amount);
  }

  CheckTransferResponse checkInTrace(
      String traceparent, UUID transferId, String iban, String amount) {
    var headers = new Metadata();
    headers.put(TRACE, traceparent);
    return check(headers, transferId.toString(), iban, amount);
  }

  private CheckTransferResponse check(
      Metadata headers, String transferId, String receiverIban, String amount) {
    return FraudServiceGrpc.newBlockingStub(channel)
        .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
        .withDeadlineAfter(10, TimeUnit.SECONDS)
        .checkTransfer(
            CheckTransferRequest.newBuilder()
                .setTransferId(transferId)
                .setReceiverIban(receiverIban)
                .setAmount(amount)
                .build());
  }

  /** Hatanın çağırana görünen her şeyi; ayrıntı yoksa {@code domain} ve {@code reason} boştur. */
  static Failure failureOf(Runnable call) {
    try {
      call.run();
    } catch (StatusRuntimeException e) {
      var details = StatusProto.fromThrowable(e).getDetailsList();
      var info = ErrorInfo.getDefaultInstance();
      try {
        if (!details.isEmpty()) {
          info = details.getFirst().unpack(ErrorInfo.class);
        }
      } catch (InvalidProtocolBufferException invalid) {
        throw new AssertionError(invalid);
      }
      return new Failure(
          e.getStatus().getCode(),
          info.getDomain(),
          info.getReason(),
          String.valueOf(e.getStatus().getDescription()));
    }
    throw new AssertionError("Çağrı hata vermedi");
  }

  ManagedChannel channel() {
    return channel;
  }

  @Override
  public void close() {
    channel.shutdownNow();
  }

  record Failure(Status.Code code, String domain, String reason, String description) {
    boolean is(Status.Code code, String reason) {
      return this.code == code && domain.equals("bank.fraud") && this.reason.equals(reason);
    }
  }
}
