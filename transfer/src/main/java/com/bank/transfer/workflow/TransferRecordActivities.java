package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.UUID;

/** Müşterinin gördüğü durumu yazar. Tekrarları etkisizdir. */
@ActivityInterface
public interface TransferRecordActivities {

  void complete(UUID transferId);

  void markNotified(UUID transferId);

  void requireAttention(UUID transferId);
}
