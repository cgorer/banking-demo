package com.bank.transfer.client;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import java.util.UUID;

/**
 * Havalenin kimliğini {@code x-transfer-id} olarak gönderir; katılımcı onu loglarına yazar. İş
 * kararı buna değil, mesajdaki {@code transfer_id}'ye dayanır (SPEC 19.3.4).
 */
class TransferIdInterceptor implements ClientInterceptor {

  static final CallOptions.Key<UUID> TRANSFER_ID = CallOptions.Key.create("transferId");

  private static final Metadata.Key<String> HEADER =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);

  @Override
  public <Q, R> ClientCall<Q, R> interceptCall(
      MethodDescriptor<Q, R> method, CallOptions options, Channel next) {
    var transferId = options.getOption(TRANSFER_ID);
    return new SimpleForwardingClientCall<>(next.newCall(method, options)) {
      @Override
      public void start(Listener<R> listener, Metadata headers) {
        if (transferId != null) {
          headers.put(HEADER, transferId.toString());
        }
        super.start(listener, headers);
      }
    };
  }
}
