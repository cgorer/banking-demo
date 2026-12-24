package com.bank.transfer.client;

import com.bank.fastgateway.v1.GetPaymentRequest;
import com.bank.fastgateway.v1.GetPaymentResponse;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.SendPaymentRequest;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.domain.TransferOrder;
import java.util.UUID;

public class FastGatewayClient {

  private final ParticipantGrpc grpc;

  FastGatewayClient(ParticipantGrpc grpc) {
    this.grpc = grpc;
  }

  public CallOutcome send(UUID transferId, TransferOrder order) {
    var request =
        SendPaymentRequest.newBuilder()
            .setTransferId(transferId.toString())
            .setSenderIban(order.senderIban().value())
            .setReceiverIban(order.receiverIban().value())
            .setAmount(order.amount().toString())
            .build();
    return grpc.call(
        transferId,
        PaymentServiceGrpc.getSendPaymentMethod(),
        request,
        answer ->
            switch (answer.getResultCase()) {
              case ACCEPTED -> new Success();
              case REJECTION -> GrpcOutcomeClassifier.classifyRejection(answer.getRejection());
              case RESULT_NOT_SET -> GrpcOutcomeClassifier.noResult();
            });
  }

  /** Sonucu belirsiz bir gönderimden sonra karşı bankanın kararını sorar. */
  public DecisionLookup query(UUID transferId) {
    return grpc.call(
        transferId,
        PaymentServiceGrpc.getGetPaymentMethod(),
        GetPaymentRequest.newBuilder().setTransferId(transferId.toString()).build(),
        FastGatewayClient::lookup,
        // Hata, ayrıntılı bile olsa, saklanmış bir karar değildir.
        failure -> new DecisionLookup.NoAnswer(failure.toString()));
  }

  private static DecisionLookup lookup(GetPaymentResponse answer) {
    return switch (answer.getResultCase()) {
      case ACCEPTED -> new DecisionLookup.Accepted();
      case REJECTION ->
          GrpcOutcomeClassifier.classifyRejection(answer.getRejection())
                  instanceof Rejected(var status, var code)
              ? new DecisionLookup.Rejected(code)
              : new DecisionLookup.NoAnswer("Tanınmayan ret: " + answer.getRejection());
      case NOT_FOUND -> new DecisionLookup.NotFound();
      case RESULT_NOT_SET -> new DecisionLookup.NoAnswer("Cevap sonuç taşımıyor");
    };
  }
}
