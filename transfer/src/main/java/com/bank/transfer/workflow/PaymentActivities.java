package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.UUID;

@ActivityInterface
public interface PaymentActivities {

  /** İsteğin karşı tarafta kesinlikle işlenmediğini bildiren hatanın türü. */
  String NOT_PROCESSED = "NOT_PROCESSED";

  /**
   * Ödemeyi karşı bankaya gönderir. Temporal bunu asla kendiliğinden tekrarlamamalıdır: sonucu
   * belirsiz bir gönderimden sonra önce sorgu yapılır (SPEC-temporal 3.4).
   */
  StepResult sendPayment(UUID transferId);
}
