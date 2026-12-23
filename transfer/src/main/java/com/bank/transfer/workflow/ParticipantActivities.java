package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.UUID;

/** FAST dışındaki katılımcı çağrıları. */
@ActivityInterface
public interface ParticipantActivities {

  StepResult checkFraud(UUID transferId);

  StepResult placeHold(UUID transferId);

  StepResult captureHold(UUID transferId);

  /** Blokeyi kaldırır; tek telafi budur. */
  StepResult releaseHold(UUID transferId);

  /**
   * Yalnızca eski kodla sonuçlanmış havalelerde çalışır: bildirim olayı eksikse {@code outbox}'a
   * yazar (SPEC 18.3.6). Yeni havalenin olayı sonucuyla birlikte yazılır.
   */
  StepResult notifyCustomer(UUID transferId);
}
