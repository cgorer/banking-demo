package com.bank.transfer.client;

import com.bank.transfer.domain.TransferOrder;
import java.util.UUID;

public class FastGatewayClient {

  private static final String PAYMENT = "/payments/{transferId}";

  private final ParticipantHttp http;

  FastGatewayClient(ParticipantHttp http) {
    this.http = http;
  }

  public CallOutcome send(UUID transferId, TransferOrder order) {
    return http.put(
        PAYMENT,
        transferId,
        new PaymentRequest(
            order.senderIban().value(), order.receiverIban().value(), order.amount().toString()),
        answer -> answer.text("status").equals("ACCEPTED"));
  }

  /** Sonucu belirsiz bir gönderimden sonra karşı bankanın kararını sorar. */
  public PaymentLookup query(UUID transferId) {
    return http.get(
        PAYMENT,
        transferId,
        answer -> lookup(transferId, answer),
        failure -> new PaymentLookup.NoAnswer(failure.toString()));
  }

  private static PaymentLookup lookup(UUID transferId, HttpAnswer answer) {
    if (answer.status() == 404 && answer.problemCode().equals("PAYMENT_NOT_FOUND")) {
      return new PaymentLookup.NotFound();
    }
    if (answer.isSuccessful() && answer.text("transferId").equals(transferId.toString())) {
      var rejectionCode = answer.text("rejectionCode");
      if (answer.text("status").equals("ACCEPTED")) {
        return new PaymentLookup.Accepted();
      }
      if (answer.text("status").equals("REJECTED") && !rejectionCode.isBlank()) {
        return new PaymentLookup.Rejected(rejectionCode);
      }
    }
    return new PaymentLookup.NoAnswer("HTTP " + answer.status());
  }

  private record PaymentRequest(String senderIban, String receiverIban, String amount) {}
}
