package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.bank.fastgateway.domain.PaymentDecision;
import com.bank.fastgateway.v1.PaymentRejection;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GrpcContractTest {

  /** Simülatör FAST_REJECTED üretmez; sözleşmede gerçek karşı taraf için durur. */
  @Test
  void everyDomainRejectionIsInTheContract() {
    assertThat(Arrays.stream(PaymentRejection.values()).map(Enum::name))
        .containsExactlyInAnyOrder(
            "PAYMENT_REJECTION_UNSPECIFIED",
            "UNRECOGNIZED",
            "FAST_REJECTED",
            PaymentDecision.RECEIVER_ACCOUNT_CLOSED.name());
    assertThat(PaymentDecision.values()).hasSize(2);
  }

  /** Her servis kodu yalnızca kendi sözleşmesinden üretir. */
  @ParameterizedTest
  @ValueSource(
      strings = {"com.bank.account.v1.HoldServiceGrpc", "com.bank.fraud.v1.FraudServiceGrpc"})
  void otherContractsAreNotGenerated(String className) {
    assertThatExceptionOfType(ClassNotFoundException.class)
        .isThrownBy(() -> Class.forName(className));
  }
}
