package com.bank.stock;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GrpcContractTest {

  /** Her servis kodu yalnızca kendi sözleşmesinden üretir. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "com.bank.account.v1.HoldServiceGrpc",
        "com.bank.fastgateway.v1.PaymentServiceGrpc",
        "com.bank.fraud.v1.FraudServiceGrpc"
      })
  void otherContractsAreNotGenerated(String className) {
    assertThatExceptionOfType(ClassNotFoundException.class)
        .isThrownBy(() -> Class.forName(className));
  }
}
