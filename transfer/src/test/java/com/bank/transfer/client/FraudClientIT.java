package com.bank.transfer.client;

import static io.grpc.Status.Code.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.CheckTransferResponse.Rejection;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.TransferOrder;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Fraud'a giden istek ve cevabın anlamı. Hataların sınıfı {@link ParticipantGrpcIT} içindedir. */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class FraudClientIT {

  private static final Metadata.Key<String> LOG_ID =
      Metadata.Key.of("x-transfer-id", Metadata.ASCII_STRING_MARSHALLER);
  private static final TransferOrder ORDER =
      new TransferOrder(
          new Iban("TR060006200000000000001001"),
          new Iban("TR540006400000000000002001"),
          Amount.parse("100"));

  private static final FakeFraud FRAUD = new FakeFraud();
  private static final FakeGrpcServer SERVER =
      new FakeGrpcServer(() -> ServerInterceptors.intercept(FRAUD, new HeaderRecorder()));

  private static volatile CheckTransferResponse answer;
  private static volatile StatusRuntimeException failure;
  private static volatile CheckTransferRequest received;
  private static volatile Metadata receivedHeaders;

  @Autowired FraudClient fraud;

  private final UUID id = UUID.randomUUID();

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.fraud.target", SERVER::target);
    registry.add("participants.connect-timeout", () -> "1s");
    for (var name : List.of("account", "fraud", "fast-gateway")) {
      registry.add("participants." + name + ".base-url", () -> "http://localhost:1");
      registry.add("participants." + name + ".response-timeout", () -> "2s");
    }
  }

  @BeforeEach
  void answerNormally() {
    failure = null;
  }

  @AfterAll
  static void stop() {
    SERVER.close();
  }

  @Test
  void approvalIsSuccessAndTheRequestCarriesTheOrder() {
    answer = CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build();

    assertThat(fraud.check(id, ORDER)).isEqualTo(new Success());

    assertThat(received)
        .isEqualTo(
            CheckTransferRequest.newBuilder()
                .setTransferId(id.toString())
                .setReceiverIban("TR540006400000000000002001")
                .setAmount("100.00")
                .build());
  }

  /** Katılımcının logları için; aynı kanaldan giden her çağrı kendi kimliğini taşır. */
  @Test
  void everyCallCarriesItsOwnTransferIdForTheLogs() {
    answer = CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build();

    for (var transferId : List.of(id, UUID.randomUUID())) {
      fraud.check(transferId, ORDER);

      assertThat(receivedHeaders.getAll(LOG_ID)).containsExactly(transferId.toString());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = Rejection.class,
      names = {"FRAUD_LIMIT_EXCEEDED", "FRAUD_BLACKLISTED"})
  void rejectionKeepsItsCode(Rejection rejection) {
    answer = CheckTransferResponse.newBuilder().setRejection(rejection).build();

    assertThat(fraud.check(id, ORDER)).isEqualTo(new Rejected(422, rejection.name()));
  }

  @Test
  void answerWithoutAKnownResultIsUnknown() {
    for (var unclear :
        List.of(
            CheckTransferResponse.newBuilder(),
            CheckTransferResponse.newBuilder().setRejection(Rejection.REJECTION_UNSPECIFIED),
            CheckTransferResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();

      assertThat(fraud.check(id, ORDER)).isInstanceOf(Unknown.class);
    }
  }

  /** Yalnızca fraud'un kendi alanıyla ({@code bank.fraud}) gelen ayrıntı kesinlik taşır. */
  @Test
  void refusalOfTheFraudServiceItselfIsRecognized() {
    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.fraud", "TEMPORARILY_UNAVAILABLE");
    assertThat(fraud.check(id, ORDER)).isInstanceOf(NotProcessed.class);

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.account", "TEMPORARILY_UNAVAILABLE");
    assertThat(fraud.check(id, ORDER)).isInstanceOf(Unknown.class);
  }

  private static final class FakeFraud extends FraudServiceGrpc.FraudServiceImplBase {
    @Override
    public void checkTransfer(
        CheckTransferRequest request, StreamObserver<CheckTransferResponse> response) {
      received = request;
      if (failure != null) {
        response.onError(failure);
        return;
      }
      response.onNext(answer);
      response.onCompleted();
    }
  }

  private static final class HeaderRecorder implements ServerInterceptor {
    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(
        ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
      receivedHeaders = headers;
      return next.startCall(call, headers);
    }
  }
}
