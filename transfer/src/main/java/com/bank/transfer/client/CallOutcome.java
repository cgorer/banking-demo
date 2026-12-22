package com.bank.transfer.client;

/** Uzak çağrının sonucu; saga'nın sonraki adımını yalnızca bu tip belirler (SPEC 4.1). */
public sealed interface CallOutcome {

  /** İş yapıldı. */
  record Success() implements CallOutcome {}

  /**
   * İş kesinlikle yapılmadı.
   *
   * @param status HTTP durumu; {@code 422} ile diğer {@code 4xx}'ler farklı ele alınır (SPEC 4.2)
   * @param code sözleşmedeki hata kodu; cevapta okunabilir bir kod yoksa {@code HTTP_404} gibi
   */
  record Rejected(int status, String code) implements CallOutcome {}

  /** İstek karşı tarafta kesinlikle işlenmedi. */
  record NotProcessed(String reason) implements CallOutcome {}

  /** İşin yapılıp yapılmadığı bilinmiyor. */
  record Unknown(String reason) implements CallOutcome {}
}
