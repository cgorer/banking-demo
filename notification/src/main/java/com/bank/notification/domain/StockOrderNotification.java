package com.bank.notification.domain;

import java.text.DecimalFormat;
import java.util.UUID;

/**
 * Bir hisse emrinin sonucunu müşteriye bildirir.
 *
 * @param failureCode yalnızca başarısız sonuçta bulunur
 */
public record StockOrderNotification(
    UUID orderId,
    Iban senderIban,
    Symbol symbol,
    long quantity,
    Amount price,
    Amount amount,
    Outcome outcome,
    StockOrderFailureCode failureCode) {

  public StockOrderNotification {
    if (quantity < 1) {
      throw new IllegalArgumentException("quantity en az 1 olmalı");
    }
    if (outcome == null) {
      throw new IllegalArgumentException("outcome zorunludur");
    }
    if ((outcome == Outcome.COMPLETED) != (failureCode == null)) {
      throw new IllegalArgumentException("failureCode sonuçla uyuşmuyor");
    }
  }

  /** Müşteriye giden metin. */
  public String message() {
    var order =
        "%s adet %s alım emriniz"
            .formatted(new DecimalFormat("#,##0", Amount.TURKISH).format(quantity), symbol.value());
    return switch (outcome) {
      case COMPLETED ->
          "%s gerçekleşti. Hesabınızdan %s TL düşüldü.".formatted(order, amount.formatted());
      case REJECTED, FAILED ->
          "%s yapılamadı: %s. Hesabınızdan para düşmedi."
              .formatted(order, failureCode.customerReason());
    };
  }
}
