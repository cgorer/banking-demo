package com.bank.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldResponse;
import com.bank.fastgateway.v1.GetPaymentResponse;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.transfer.domain.FailureCode;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.EnumDescriptor;
import com.google.protobuf.Descriptors.EnumValueDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor.JavaType;
import com.google.protobuf.Descriptors.MethodDescriptor;
import io.grpc.ServiceDescriptor;
import io.grpc.protobuf.ProtoMethodDescriptorSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Sözleşmelerin SPEC 19.3.1'deki kuralları; üretilen kodun kendisi sınanmaz. */
class GrpcContractTest {

  static Stream<MethodDescriptor> methods() {
    return Stream.of(
            HoldServiceGrpc.getServiceDescriptor(),
            FraudServiceGrpc.getServiceDescriptor(),
            PaymentServiceGrpc.getServiceDescriptor())
        .map(ServiceDescriptor::getMethods)
        .flatMap(methods -> methods.stream())
        .map(method -> (ProtoMethodDescriptorSupplier) method.getSchemaDescriptor())
        .map(ProtoMethodDescriptorSupplier::getMethodDescriptor);
  }

  static Stream<EnumDescriptor> rejections() {
    return Stream.of(
        PlaceHoldResponse.Rejection.getDescriptor(),
        CheckTransferResponse.Rejection.getDescriptor(),
        PaymentRejection.getDescriptor());
  }

  @Test
  void definesTheSixCalls() {
    assertThat(methods().map(MethodDescriptor::getFullName))
        .containsExactlyInAnyOrder(
            "bank.account.v1.HoldService.PlaceHold",
            "bank.account.v1.HoldService.CaptureHold",
            "bank.account.v1.HoldService.ReleaseHold",
            "bank.fraud.v1.FraudService.CheckTransfer",
            "bank.fastgateway.v1.PaymentService.SendPayment",
            "bank.fastgateway.v1.PaymentService.GetPayment");
  }

  /** Bütün alanları {@code result} içinde olmayan cevapta, boş mesaj başarı sanılabilirdi. */
  @ParameterizedTest
  @MethodSource("methods")
  void everyAnswerIsAnExplicitResult(MethodDescriptor method) {
    var response = method.getOutputType();

    assertThat(response.getRealOneofs()).singleElement().returns("result", o -> o.getName());
    assertThat(response.getFields())
        .isNotEmpty()
        .allMatch(field -> field.getRealContainingOneof() != null);
  }

  @ParameterizedTest
  @MethodSource("methods")
  void requestsCarryOnlyText(MethodDescriptor method) {
    Descriptor request = method.getInputType();

    assertThat(request.findFieldByName("transfer_id")).isNotNull();
    assertThat(request.getFields()).allMatch(field -> field.getJavaType() == JavaType.STRING);
  }

  /** Ret kodunun adı müşteriye dönen {@code failureCode} olur. */
  @ParameterizedTest
  @MethodSource("rejections")
  void everyRejectionIsAFailureCode(EnumDescriptor rejection) {
    assertThat(rejection.findValueByNumber(0).getName()).endsWith("_UNSPECIFIED");
    assertThat(rejection.getValues().stream().skip(1).map(EnumValueDescriptor::getName))
        .isNotEmpty()
        .allSatisfy(name -> assertThat(FailureCode.valueOf(name)).isNotNull());
  }

  @Test
  void paymentLookupCanSayNotFound() {
    assertThat(GetPaymentResponse.getDescriptor().findFieldByName("not_found")).isNotNull();
  }
}
