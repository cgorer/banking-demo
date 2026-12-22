package com.bank.transfer.client;

/** Karşı bankaya "bu ödeme ne oldu?" sorusunun cevabı (SPEC 4.3). */
public sealed interface PaymentLookup {

  record Accepted() implements PaymentLookup {}

  record Rejected(String code) implements PaymentLookup {}

  /** Ödeme şu an kayıtlı değil. Ret değildir: yoldaki istek sonradan ulaşabilir. */
  record NotFound() implements PaymentLookup {}

  /** Karşı bankanın kararı öğrenilemedi. */
  record NoAnswer(String reason) implements PaymentLookup {}
}
