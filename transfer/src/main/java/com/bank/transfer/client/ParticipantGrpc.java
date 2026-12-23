package com.bank.transfer.client;

import io.grpc.CallOptions;
import io.grpc.ConnectivityState;
import io.grpc.Deadline;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.channel.ChannelOption;
import io.grpc.stub.ClientCalls;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Tek bir katılımcıya gRPC isteği gönderir. Hata fırlatmaz; her sonuç bir değere çevrilir. */
class ParticipantGrpc implements AutoCloseable {

  private final ManagedChannel channel;
  private final String errorDomain;
  private final Duration connectTimeout;
  private final Duration deadline;

  /**
   * @param target {@code dns:///} adresi; ad birden çok örneğe çözülürse çağrılar dağıtılır
   * @param errorDomain katılımcının hata ayrıntılarındaki {@code domain}
   */
  ParticipantGrpc(
      String target, String errorDomain, Duration connectTimeout, Duration responseTimeout) {
    this.errorDomain = errorDomain;
    this.connectTimeout = connectTimeout;
    // gRPC'nin deadline'ı bağlantı kurulmasını da kapsar.
    this.deadline = connectTimeout.plus(responseTimeout);
    this.channel =
        NettyChannelBuilder.forTarget(target)
            .usePlaintext()
            .withOption(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) connectTimeout.toMillis())
            .defaultLoadBalancingPolicy("round_robin")
            // Tekrar kararı saga'ya aittir (SPEC 4.4).
            .disableRetry()
            .build();
  }

  <Q, R> CallOutcome call(
      MethodDescriptor<Q, R> method, Q request, Function<R, CallOutcome> onAnswer) {
    var expiry = Deadline.after(deadline.toMillis(), TimeUnit.MILLISECONDS);
    reconnectIfBroken();
    R answer;
    try {
      answer =
          ClientCalls.blockingUnaryCall(
              channel, method, CallOptions.DEFAULT.withDeadline(expiry), request);
    } catch (RuntimeException e) {
      return GrpcOutcomeClassifier.classify(e, errorDomain);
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

  @Override
  public void close() {
    channel.shutdownNow();
  }
}
