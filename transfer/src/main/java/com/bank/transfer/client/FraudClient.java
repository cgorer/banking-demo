package com.bank.transfer.client;

import com.bank.transfer.domain.TransferOrder;
import java.util.UUID;

public class FraudClient {

  private final ParticipantHttp http;

  FraudClient(ParticipantHttp http) {
    this.http = http;
  }

  public CallOutcome check(UUID transferId, TransferOrder order) {
    return http.put(
        "/fraud-checks/{transferId}",
        transferId,
        new FraudCheckRequest(order.receiverIban().value(), order.amount().toString()),
        answer -> answer.text("decision").equals("APPROVED"));
  }

  private record FraudCheckRequest(String receiverIban, String amount) {}
}
