package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import io.temporal.activity.ActivityInterface;
import java.util.UUID;

/** Müşterinin gördüğü durumu yazar. Tekrarları etkisizdir. */
@ActivityInterface
public interface TransferRecordActivities {

  void complete(UUID transferId);

  /** İş kuralı reddi. */
  void reject(UUID transferId, FailureCode failureCode);

  /** Teknik nedenle yapılamadı. */
  void fail(UUID transferId, FailureCode failureCode);

  /**
   * Bu ve sonraki activity yalnızca eski kodla sonuçlanmış havalelerin geçmişindedir (SPEC 18.3.6).
   * Hiçbir şey yazmaz; silinirse o havaleler bitemez.
   */
  void markNotified(UUID transferId);

  void markNotificationFailed(UUID transferId);

  /** Havale ilerleyemiyor: bir insan bakmalıdır. */
  void requireAttention(UUID transferId);
}
