package com.bank.transfer.workflow;

import com.bank.transfer.domain.FailureCode;
import java.util.UUID;

/** Müşterinin gördüğü durumu yazar. Tekrarları etkisizdir. */
public interface OutcomeActivities {

  void complete(UUID id);

  /** İş kuralı reddi. */
  void reject(UUID id, FailureCode failureCode);

  /** Teknik nedenle yapılamadı. */
  void fail(UUID id, FailureCode failureCode);

  /** İşlem ilerleyemiyor: bir insan bakmalıdır. */
  void requireAttention(UUID id);
}
