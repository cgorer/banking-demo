package com.bank.fraud.grpc;

import com.bank.fraud.domain.Amount;
import com.bank.fraud.domain.FraudDecision;
import com.bank.fraud.domain.Iban;
import com.bank.fraud.domain.StrictUuid;
import com.bank.fraud.service.FraudCheckService;
import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.CheckTransferResponse.Rejection;
import com.bank.fraud.v1.FraudServiceGrpc;
import io.grpc.stub.StreamObserver;
import java.util.UUID;
import org.springframework.grpc.server.service.GrpcService;

/** Ret bir hata değil, cevaptır (SPEC 19.3.2). Hataları {@link GrpcErrorAdvice} çevirir. */
@GrpcService
class FraudGrpcService extends FraudServiceGrpc.FraudServiceImplBase {

  private final FraudCheckService service;

  FraudGrpcService(FraudCheckService service) {
    this.service = service;
  }

  @Override
  public void checkTransfer(
      CheckTransferRequest request, StreamObserver<CheckTransferResponse> response) {
    var check = Check.of(request);
    var decision = service.check(check.transferId(), check.receiverIban(), check.amount());
    response.onNext(answer(decision));
    response.onCompleted();
  }

  private static CheckTransferResponse answer(FraudDecision decision) {
    var response = CheckTransferResponse.newBuilder();
    return switch (decision) {
      case APPROVED -> response.setApproved(Approved.getDefaultInstance()).build();
      case FRAUD_LIMIT_EXCEEDED -> response.setRejection(Rejection.FRAUD_LIMIT_EXCEEDED).build();
      case FRAUD_BLACKLISTED -> response.setRejection(Rejection.FRAUD_BLACKLISTED).build();
    };
  }

  private record Check(UUID transferId, Iban receiverIban, Amount amount) {

    /** Yalnızca buradaki hata "geçersiz istek"tir; iş sırasında oluşan aynı tipte hata değildir. */
    static Check of(CheckTransferRequest request) {
      try {
        return new Check(
            StrictUuid.parse(request.getTransferId()),
            new Iban(request.getReceiverIban()),
            Amount.parse(request.getAmount()));
      } catch (IllegalArgumentException e) {
        throw new InvalidRequestException(e);
      }
    }
  }
}
