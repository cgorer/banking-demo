package com.bank.transfer.domain;

import java.math.BigDecimal;

/**
 * Müşterinin istediği alım: tam {@code price}'tan {@code quantity} adet. İki istek, bu dört alan
 * eşitse aynı içeriktedir.
 */
public record StockPurchase(Iban senderIban, Symbol symbol, Long quantity, Amount price) {

  /** Sözleşme ve veritabanı en fazla 17 basamaklı tam kısım taşır. */
  private static final BigDecimal LIMIT = BigDecimal.TEN.pow(17);

  public StockPurchase {
    if (senderIban == null || symbol == null || quantity == null || price == null) {
      throw new IllegalArgumentException("senderIban, symbol, quantity ve price zorunludur");
    }
    if (quantity < 1) {
      throw new IllegalArgumentException("Adet en az 1 olmalı");
    }
    if (total(quantity, price).compareTo(LIMIT) >= 0) {
      throw new IllegalArgumentException("Toplam tutar çok büyük");
    }
  }

  /** Hesaptan düşülecek para. */
  public Amount amount() {
    return new Amount(total(quantity, price));
  }

  private static BigDecimal total(long quantity, Amount price) {
    return price.value().multiply(BigDecimal.valueOf(quantity));
  }
}
