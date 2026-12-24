package com.bank.transfer.client;

import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.ReleaseHoldRequest;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import java.util.UUID;

/** {@code transferId}, havalenin ya da hisse emrinin kimliğidir (SPEC-hisse 4.3). */
public class AccountClient {

  private final ParticipantGrpc grpc;

  AccountClient(ParticipantGrpc grpc) {
    this.grpc = grpc;
  }

  public CallOutcome hold(UUID transferId, Iban iban, Amount amount) {
    var request =
        PlaceHoldRequest.newBuilder()
            .setTransferId(transferId.toString())
            .setIban(iban.value())
            .setAmount(amount.toString())
            .build();
    return grpc.call(
        transferId,
        HoldServiceGrpc.getPlaceHoldMethod(),
        request,
        answer ->
            switch (answer.getResultCase()) {
              case PLACED -> new Success();
              case REJECTION -> GrpcOutcomeClassifier.classifyRejection(answer.getRejection());
              case RESULT_NOT_SET -> GrpcOutcomeClassifier.noResult();
            });
  }

  public CallOutcome capture(UUID transferId) {
    return grpc.call(
        transferId,
        HoldServiceGrpc.getCaptureHoldMethod(),
        CaptureHoldRequest.newBuilder().setTransferId(transferId.toString()).build(),
        answer -> answer.hasCaptured() ? new Success() : GrpcOutcomeClassifier.noResult());
  }

  public CallOutcome release(UUID transferId) {
    return grpc.call(
        transferId,
        HoldServiceGrpc.getReleaseHoldMethod(),
        ReleaseHoldRequest.newBuilder().setTransferId(transferId.toString()).build(),
        answer -> answer.hasReleased() ? new Success() : GrpcOutcomeClassifier.noResult());
  }
}
