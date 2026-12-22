package com.bank.transfer.client;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferStatus;

public class NotificationClient {

  private final ParticipantHttp http;

  NotificationClient(ParticipantHttp http) {
    this.http = http;
  }

  /** Yalnızca sonucu kesinleşmiş havale bildirilir. */
  public CallOutcome send(Transfer transfer) {
    if (transfer.status() == TransferStatus.PENDING) {
      throw new IllegalArgumentException("Havale sonuçlanmadı: " + transfer.id());
    }
    var order = transfer.order();
    return http.put(
        "/notifications/{transferId}",
        transfer.id(),
        new NotificationRequest(
            order.senderIban().value(),
            order.receiverIban().value(),
            order.amount().toString(),
            transfer.status(),
            transfer.failureCode()),
        answer -> answer.text("status").equals("SENT"));
  }

  private record NotificationRequest(
      String senderIban,
      String receiverIban,
      String amount,
      TransferStatus outcome,
      FailureCode failureCode) {}
}
