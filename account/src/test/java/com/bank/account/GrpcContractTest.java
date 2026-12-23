package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.bank.account.domain.HoldRejection;
import com.bank.account.v1.PlaceHoldResponse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GrpcContractTest {

  @Test
  void rejectionsMatchTheDomain() {
    assertThat(Arrays.stream(PlaceHoldResponse.Rejection.values()).map(Enum::name))
        .containsExactlyInAnyOrder(
            "REJECTION_UNSPECIFIED",
            "UNRECOGNIZED",
            HoldRejection.INSUFFICIENT_FUNDS.name(),
            HoldRejection.ACCOUNT_NOT_FOUND.name());
    assertThat(HoldRejection.values()).hasSize(2);
  }

  /** Her servis kodu yalnızca kendi sözleşmesinden üretir. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "com.bank.fraud.v1.FraudServiceGrpc",
        "com.bank.fastgateway.v1.PaymentServiceGrpc"
      })
  void otherContractsAreNotGenerated(String className) {
    assertThatExceptionOfType(ClassNotFoundException.class)
        .isThrownBy(() -> Class.forName(className));
  }
}
