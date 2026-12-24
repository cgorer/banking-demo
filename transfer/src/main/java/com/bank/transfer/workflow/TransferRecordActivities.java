package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.UUID;

/** Havalenin durumu. */
@ActivityInterface
public interface TransferRecordActivities extends OutcomeActivities {

  /**
   * Bu ve sonraki activity yalnızca eski kodla sonuçlanmış havalelerin geçmişindedir (SPEC 18.3.6).
   * Hiçbir şey yazmaz; silinirse o havaleler bitemez.
   */
  void markNotified(UUID transferId);

  void markNotificationFailed(UUID transferId);
}
