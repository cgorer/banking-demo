package com.bank.fastgateway.grpc;

import com.bank.fastgateway.domain.Amount;
import com.bank.fastgateway.domain.Iban;
import com.bank.fastgateway.domain.PaymentDecision;
import com.bank.fastgateway.domain.PaymentOrder;
import com.bank.fastgateway.domain.StrictUuid;
import com.bank.fastgateway.service.PaymentService;
import com.bank.fastgateway.v1.GetPaymentRequest;
import com.bank.fastgateway.v1.GetPaymentResponse;
import com.bank.fastgateway.v1.GetPaymentResponse.NotFound;
import com.bank.fastgateway.v1.PaymentAccepted;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.SendPaymentRequest;
import com.bank.fastgateway.v1.SendPaymentResponse;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;
import org.springframework.grpc.server.service.GrpcService;

/**
 * Ret bir hata değil, cevaptır (SPEC 19.3.2). Fırlatılan istisnaları {@link GrpcErrorAdvice}
 * çevirir.
 */
@GrpcService
class PaymentGrpcService extends PaymentServiceGrpc.PaymentServiceImplBase {

  private final PaymentService service;

  PaymentGrpcService(PaymentService service) {
    this.service = service;
  }

  /**
   * Cevap vermeyen modda metot cevap yazmadan döner: thread boşa çıkar, çağrı çağıranın deadline'ı
   * dolana kadar açık kalır.
   */
  @Override
  public void sendPayment(
      SendPaymentRequest request, StreamObserver<SendPaymentResponse> response) {
    var order =
        parse(() ->
            new PaymentOrder(
                StrictUuid.parse(request.getTransferId()),
                new Iban(request.getSenderIban()),
                new Iban(request.getReceiverIban()),
                Amount.parse(request.getAmount())));

    service.pay(order).ifPresent(decision -> answer(response, sent(decision)));
  }

  @Override
  public void getPayment(GetPaymentRequest request, StreamObserver<GetPaymentResponse> response) {
    var transferId = parse(() -> StrictUuid.parse(request.getTransferId()));

    answer(
        response,
        service
            .find(transferId)
            .map(PaymentGrpcService::found)
            .orElseGet(() ->
                GetPaymentResponse.newBuilder()
                    .setNotFound(NotFound.getDefaultInstance())
                    .build()));
  }

  private static SendPaymentResponse sent(PaymentDecision decision) {
    var response = SendPaymentResponse.newBuilder();
    return switch (decision) {
      case ACCEPTED -> response.setAccepted(PaymentAccepted.getDefaultInstance()).build();
      case RECEIVER_ACCOUNT_CLOSED ->
          response.setRejection(PaymentRejection.RECEIVER_ACCOUNT_CLOSED).build();
    };
  }

  private static GetPaymentResponse found(PaymentDecision decision) {
    var response = GetPaymentResponse.newBuilder();
    return switch (decision) {
      case ACCEPTED -> response.setAccepted(PaymentAccepted.getDefaultInstance()).build();
      case RECEIVER_ACCOUNT_CLOSED ->
          response.setRejection(PaymentRejection.RECEIVER_ACCOUNT_CLOSED).build();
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
