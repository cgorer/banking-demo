package com.bank.notification.messaging;

import com.bank.notification.domain.Amount;
import com.bank.notification.domain.FailureCode;
import com.bank.notification.domain.Iban;
import com.bank.notification.domain.Notification;
import com.bank.notification.domain.Outcome;
import com.bank.notification.domain.TransferResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/** Sözleşmesi {@code contracts/transfer-events.schema.json}; tanınmayan alanlar yok sayılır. */
record TransferFinished(
    UUID transferId,
    Iban senderIban,
    Iban receiverIban,
    Amount amount,
    Outcome outcome,
    @JsonProperty(required = true) FailureCode failureCode) {

  TransferFinished {
    if (transferId == null || senderIban == null || receiverIban == null || amount == null) {
      throw new IllegalArgumentException(
          "transferId, senderIban, receiverIban ve amount zorunludur");
    }
  }

  Notification toNotification() {
    return new Notification(
        transferId, senderIban, receiverIban, amount, new TransferResult(outcome, failureCode));
  }
}
