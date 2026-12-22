package com.bank.notification.domain;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.UUID;

/** Bir havalenin sonucunu gönderene bildirir. */
public record Notification(
    UUID transferId, Iban senderIban, Iban receiverIban, Amount amount, TransferResult result) {

  /** Müşteriye giden metin. */
  public String message() {
    var transfer =
        "%s hesabına %s TL FAST havaleniz".formatted(receiverIban.masked(), formattedAmount());
    return switch (result.outcome()) {
      case COMPLETED -> transfer + " gönderildi.";
      case REJECTED, FAILED ->
          "%s yapılamadı: %s. Hesabınızdan para düşmedi."
              .formatted(transfer, result.failureCode().customerReason());
    };
  }

  private String formattedAmount() {
    var symbols = DecimalFormatSymbols.getInstance(Locale.of("tr", "TR"));
    return new DecimalFormat("#,##0.00", symbols).format(amount.value());
  }
}
