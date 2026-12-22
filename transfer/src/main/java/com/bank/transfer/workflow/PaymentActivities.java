package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.activity.ActivityInterface;
import java.util.Set;
import java.util.UUID;

@ActivityInterface
public interface PaymentActivities {

  /** Karşı bankanın sözleşmede tanımlı retleri; yalnızca bunlar release'e izin verir. */
  Set<FailureCode> REJECTIONS =
      Set.of(FailureCode.RECEIVER_ACCOUNT_CLOSED, FailureCode.FAST_REJECTED);

  /** İsteğin karşı tarafta kesinlikle işlenmediğini bildiren hatanın türü. */
  String NOT_PROCESSED = "NOT_PROCESSED";

  /**
   * Ödemeyi karşı bankaya gönderir. Temporal bunu asla kendiliğinden tekrarlamamalıdır: sonucu
   * belirsiz bir gönderimden sonra önce sorgu yapılır (SPEC-temporal 3.4).
   */
  StepResult sendPayment(UUID transferId);

  /**
   * Sonucu belirsiz bir gönderimden sonra karşı bankanın kararını öğrenir: önce sorar, ödeme
   * kayıtlı değilse aynı kimlikle yeniden gönderir. Yalnızca kesin kabul ya da {@link #REJECTIONS}
   * ile döner; başka her durumda hata verir ve Temporal yeniden dener.
   */
  StepResult resolvePayment(UUID transferId);
}
