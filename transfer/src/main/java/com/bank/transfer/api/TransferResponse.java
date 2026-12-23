package com.bank.transfer.api;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferStatus;
import java.util.UUID;

record TransferResponse(
    UUID transferId,
    String senderIban,
    String receiverIban,
    String amount,
    TransferStatus status,
    FailureCode failureCode,
    boolean attentionRequired) {

  static TransferResponse from(Transfer transfer) {
    var order = transfer.order();
    return new TransferResponse(
        transfer.id(),
        order.senderIban().value(),
        order.receiverIban().value(),
        order.amount().toString(),
        transfer.status(),
        transfer.failureCode(),
        transfer.attentionRequired());
  }
}
