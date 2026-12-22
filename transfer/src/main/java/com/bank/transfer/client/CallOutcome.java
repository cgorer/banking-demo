package com.bank.transfer.client;

/** Uzak çağrının sonucu; saga'nın sonraki adımını yalnızca bu tip belirler (SPEC 4.1). */
public sealed interface CallOutcome {

  /** İş yapıldı. */
  record Success() implements CallOutcome {}

  /**
   * İş kesinlikle yapılmadı.
   *
   * @param code sözleşmedeki hata kodu; cevapta okunabilir bir kod yoksa {@code HTTP_404} gibi
   */
  record Rejected(String code) implements CallOutcome {}

  /** İstek karşı tarafta kesinlikle işlenmedi. */
  record NotProcessed(String reason) implements CallOutcome {}

  /** İşin yapılıp yapılmadığı bilinmiyor. */
  record Unknown(String reason) implements CallOutcome {}
}
