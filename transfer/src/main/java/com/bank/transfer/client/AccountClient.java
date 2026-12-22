package com.bank.transfer.client;

import com.bank.transfer.domain.TransferOrder;
import java.util.Set;
import java.util.UUID;

public class AccountClient {

  private final ParticipantHttp http;

  AccountClient(ParticipantHttp http) {
    this.http = http;
  }

  public CallOutcome hold(UUID transferId, TransferOrder order) {
    return http.put(
        "/holds/{transferId}",
        transferId,
        new HoldRequest(order.senderIban().value(), order.amount().toString()),
        answer -> Set.of("HELD", "CAPTURED").contains(answer.text("state")));
  }

  public CallOutcome capture(UUID transferId) {
    return http.post(
        "/holds/{transferId}/capture",
        transferId,
        answer -> answer.text("state").equals("CAPTURED"));
  }

  public CallOutcome release(UUID transferId) {
    return http.post(
        "/holds/{transferId}/release",
        transferId,
        answer -> Set.of("RELEASED", "REJECTED").contains(answer.text("state")));
  }

  private record HoldRequest(String iban, String amount) {}
}
