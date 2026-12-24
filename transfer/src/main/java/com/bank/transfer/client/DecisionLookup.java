package com.bank.transfer.client;

/** Sonucu belirsiz bir ödeme ya da emir için "ne oldu?" sorusunun cevabı (SPEC 4.3). */
public sealed interface DecisionLookup {

  record Accepted() implements DecisionLookup {}

  record Rejected(String code) implements DecisionLookup {}

  /** İşlem şu an kayıtlı değil. Ret değildir: yoldaki istek sonradan ulaşabilir. */
  record NotFound() implements DecisionLookup {}

  /** Karşı tarafın kararı öğrenilemedi. */
  record NoAnswer(String reason) implements DecisionLookup {}
}
