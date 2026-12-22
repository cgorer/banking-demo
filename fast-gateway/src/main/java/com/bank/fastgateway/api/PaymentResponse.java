package com.bank.fastgateway.api;

import com.bank.fastgateway.domain.PaymentDecision;
import java.util.UUID;

/** Sözleşmedeki {@code Payment}: {@code rejectionCode} yalnızca ret kararında bulunur. */
sealed interface PaymentResponse {

  record Accepted(UUID transferId, String status) implements PaymentResponse {}

  record Rejected(UUID transferId, String status, PaymentDecision rejectionCode)
      implements PaymentResponse {}

  static PaymentResponse of(UUID transferId, PaymentDecision decision) {
    return switch (decision) {
      case ACCEPTED -> new Accepted(transferId, "ACCEPTED");
      case RECEIVER_ACCOUNT_CLOSED -> new Rejected(transferId, "REJECTED", decision);
    };
  }
}
