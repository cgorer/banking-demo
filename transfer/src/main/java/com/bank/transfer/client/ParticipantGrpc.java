package com.bank.transfer.client;

import io.grpc.CallOptions;
import io.grpc.ConnectivityState;
import io.grpc.Deadline;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.stub.ClientCalls;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Tek bir katılımcıya gRPC isteği gönderir. Hata fırlatmaz; her sonuç bir değere çevrilir. */
class ParticipantGrpc {

  private final ManagedChannel channel;
  private final String errorDomain;
  private final Duration connectTimeout;
  private final Duration deadline;

  /**
   * @param errorDomain katılımcının hata ayrıntılarındaki {@code domain}
   */
  ParticipantGrpc(
      ManagedChannel channel,
      String errorDomain,
      Duration connectTimeout,
      Duration responseTimeout) {
    this.channel = channel;
    this.errorDomain = errorDomain;
    this.connectTimeout = connectTimeout;
    // gRPC'nin deadline'ı bağlantı kurulmasını da kapsar.
    this.deadline = connectTimeout.plus(responseTimeout);
  }

  <Q, R> CallOutcome call(
      UUID transferId,
      MethodDescriptor<Q, R> method,
      Q request,
      Function<R, CallOutcome> onAnswer) {
    return call(
        transferId,
        method,
        request,
        onAnswer,
        failure -> GrpcOutcomeClassifier.classify(failure, errorDomain));
  }

  <Q, R, T> T call(
      UUID transferId,
      MethodDescriptor<Q, R> method,
      Q request,
      Function<R, T> onAnswer,
      Function<RuntimeException, T> onFailure) {
    var expiry = Deadline.after(deadline.toMillis(), TimeUnit.MILLISECONDS);
    reconnectIfBroken();
    var options =
        CallOptions.DEFAULT
            .withDeadline(expiry)
            .withOption(TransferIdInterceptor.TRANSFER_ID, transferId);
    R answer;
    try {
      answer = ClientCalls.blockingUnaryCall(channel, method, options, request);
    } catch (RuntimeException e) {
      return onFailure.apply(e);
    }
    return onAnswer.apply(answer);
  }

  /**
   * Bağlantısı kopuk kanal giderek uzayan aralıklarla bağlanır ve arada gelen çağrıyı denemeden
   * reddeder. Her denemenin karşı tarafa gerçekten ulaşmayı denemesi için bekleme sıfırlanır ve
   * bağlantıya, bağlantı süresi kadar zaman tanınır.
   */
  private void reconnectIfBroken() {
    if (channel.getState(false) != ConnectivityState.TRANSIENT_FAILURE) {
      return;
    }
    var changed = new CountDownLatch(1);
    channel.notifyWhenStateChanged(ConnectivityState.TRANSIENT_FAILURE, changed::countDown);
    channel.resetConnectBackoff();
    try {
      changed.await(connectTimeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
