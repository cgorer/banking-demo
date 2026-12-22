package com.bank.notification.api;

import com.bank.notification.domain.Amount;
import com.bank.notification.domain.FailureCode;
import com.bank.notification.domain.Iban;
import com.bank.notification.domain.Notification;
import com.bank.notification.domain.Outcome;
import com.bank.notification.domain.TransferResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/** {@code failureCode} başarılı sonuçta da {@code null} olarak gönderilmelidir. */
record NotificationRequest(
    Iban senderIban,
    Iban receiverIban,
    Amount amount,
    Outcome outcome,
    @JsonProperty(required = true) FailureCode failureCode) {

  NotificationRequest {
    if (senderIban == null || receiverIban == null || amount == null) {
      throw new IllegalArgumentException("senderIban, receiverIban ve amount zorunludur");
    }
    // Uyumsuz sonuç burada hata verir, böylece istek 400 alır.
    new TransferResult(outcome, failureCode);
  }

  Notification toNotification(UUID transferId) {
    return new Notification(
        transferId, senderIban, receiverIban, amount, new TransferResult(outcome, failureCode));
  }
}
