package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.activity.ActivityInterface;
import java.util.Set;
import java.util.UUID;

/**
 * Hisse emrinin içeriğini bilen adımlar. Capture ve release yalnızca kimlik istediği için {@link
 * ParticipantActivities}'tekiler kullanılır.
 */
@ActivityInterface
public interface StockOrderActivities {

  /** Hisse servisinin sözleşmede tanımlı retleri; yalnızca bunlar release'e izin verir. */
  Set<FailureCode> REJECTIONS = Set.of(FailureCode.STOCK_REJECTED);

  /** Emrin toplam tutarını bloke eder. */
  StepResult placeOrderHold(UUID orderId);

  /** {@link PaymentActivities#sendPayment} gibi: Temporal bunu kendiliğinden tekrarlamamalıdır. */
  StepResult placeOrder(UUID orderId);

  /**
   * {@link PaymentActivities#resolvePayment} gibi: önce sorar, kayıtlı değilse yeniden gönderir.
   */
  StepResult resolveOrder(UUID orderId);
}
