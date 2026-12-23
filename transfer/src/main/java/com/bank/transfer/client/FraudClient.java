package com.bank.transfer.client;

import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.domain.TransferOrder;
import java.util.UUID;

public class FraudClient {

  private final ParticipantGrpc grpc;

  FraudClient(ParticipantGrpc grpc) {
    this.grpc = grpc;
  }

  public CallOutcome check(UUID transferId, TransferOrder order) {
    var request =
        CheckTransferRequest.newBuilder()
            .setTransferId(transferId.toString())
            .setReceiverIban(order.receiverIban().value())
            .setAmount(order.amount().toString())
            .build();
    return grpc.call(
        transferId,
        FraudServiceGrpc.getCheckTransferMethod(),
        request,
        answer ->
            switch (answer.getResultCase()) {
              case APPROVED -> new Success();
              case REJECTION -> GrpcOutcomeClassifier.classifyRejection(answer.getRejection());
              case RESULT_NOT_SET -> GrpcOutcomeClassifier.noResult();
            });
  }
}
