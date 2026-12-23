package com.bank.fastgateway.grpc;

import com.google.protobuf.Any;
import com.google.rpc.ErrorInfo;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.protobuf.StatusProto;

/**
 * Servisin bilerek döndüğü hatalar. Çağıran, {@code ErrorInfo} taşımayan her hatayı belirsiz sayar
 * (SPEC 19.3.2).
 */
final class GrpcErrors {

  private static final String DOMAIN = "bank.fastgateway";

  private GrpcErrors() {}

  static StatusException error(Status.Code code, String message, String reason) {
    var info = ErrorInfo.newBuilder().setDomain(DOMAIN).setReason(reason).build();
    return StatusProto.toStatusException(
        com.google.rpc.Status.newBuilder()
            .setCode(code.value())
            .setMessage(message)
            .addDetails(Any.pack(info))
            .build());
  }
}
