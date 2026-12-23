package com.bank.fraud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.bank.fraud.domain.FraudDecision;
import com.bank.fraud.v1.CheckTransferResponse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GrpcContractTest {

  @Test
  void rejectionsMatchTheDomain() {
    assertThat(Arrays.stream(CheckTransferResponse.Rejection.values()).map(Enum::name))
        .containsExactlyInAnyOrder(
            "REJECTION_UNSPECIFIED",
            "UNRECOGNIZED",
            FraudDecision.FRAUD_LIMIT_EXCEEDED.name(),
            FraudDecision.FRAUD_BLACKLISTED.name());
    assertThat(FraudDecision.values()).hasSize(3);
  }

  /** Her servis kodu yalnızca kendi sözleşmesinden üretir. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "com.bank.account.v1.HoldServiceGrpc",
        "com.bank.fastgateway.v1.PaymentServiceGrpc"
      })
  void otherContractsAreNotGenerated(String className) {
    assertThatExceptionOfType(ClassNotFoundException.class)
        .isThrownBy(() -> Class.forName(className));
  }
}
