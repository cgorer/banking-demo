package com.bank.transfer.client;

import static io.grpc.Status.Code.FAILED_PRECONDITION;
import static io.grpc.Status.Code.NOT_FOUND;
import static io.grpc.Status.Code.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fastgateway.v1.GetPaymentRequest;
import com.bank.fastgateway.v1.GetPaymentResponse;
import com.bank.fastgateway.v1.PaymentAccepted;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.SendPaymentRequest;
import com.bank.fastgateway.v1.SendPaymentResponse;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.TransferOrder;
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

/**
 * Karşı bankaya giden istek ve cevabın anlamı. Hataların sınıfı {@link ParticipantGrpcIT}
 * içindedir.
 */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class FastGatewayClientIT {

  private static final TransferOrder ORDER =
      new TransferOrder(
          new Iban("TR060006200000000000001001"),
          new Iban("TR540006400000000000002001"),
          Amount.parse("100"));

  private static final FakeGrpcServer SERVER = new FakeGrpcServer(new FakePayments());

  private static volatile Object answer;
  private static volatile StatusRuntimeException failure;
  private static volatile boolean connectionBreaks;
  private static volatile Object received;

  @Autowired FastGatewayClient fast;

  private final UUID id = UUID.randomUUID();

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.fast-gateway.target", SERVER::target);
    registry.add("participants.connect-timeout", () -> "1s");
    for (var name : List.of("account", "fraud", "fast-gateway")) {
      registry.add("participants." + name + ".response-timeout", () -> "2s");
    }
  }

  @BeforeEach
  void answerNormally() {
    failure = null;
    connectionBreaks = false;
  }

  @AfterAll
  static void stop() {
    SERVER.close();
  }

  // --- Gönderim ---

  @Test
  void acceptedPaymentIsSuccessAndTheRequestCarriesTheOrder() {
    answer =
        SendPaymentResponse.newBuilder().setAccepted(PaymentAccepted.getDefaultInstance()).build();

    assertThat(fast.send(id, ORDER)).isEqualTo(new Success());

    assertThat(received)
        .isEqualTo(
            SendPaymentRequest.newBuilder()
                .setTransferId(id.toString())
                .setSenderIban("TR060006200000000000001001")
                .setReceiverIban("TR540006400000000000002001")
                .setAmount("100.00")
                .build());
  }

  @ParameterizedTest
  @EnumSource(
      value = PaymentRejection.class,
      names = {"RECEIVER_ACCOUNT_CLOSED", "FAST_REJECTED"})
  void rejectionKeepsItsCode(PaymentRejection rejection) {
    answer = SendPaymentResponse.newBuilder().setRejection(rejection).build();
    assertThat(fast.send(id, ORDER)).isEqualTo(new Rejected(422, rejection.name()));

    answer = GetPaymentResponse.newBuilder().setRejection(rejection).build();
    assertThat(fast.query(id)).isEqualTo(new DecisionLookup.Rejected(rejection.name()));
  }

  @Test
  void sentPaymentWithoutAKnownResultIsUnknown() {
    for (var unclear :
        List.of(
            SendPaymentResponse.newBuilder(),
            SendPaymentResponse.newBuilder()
                .setRejection(PaymentRejection.PAYMENT_REJECTION_UNSPECIFIED),
            SendPaymentResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();
      assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
    }
  }

  /** Temporal geçmişindeki sayılar REST'tekilerle aynı kalır (SPEC 19.3.6). */
  @Test
  void refusalOfTheOtherBankKeepsItsCode() {
    failure = FakeGrpcServer.error(FAILED_PRECONDITION, "bank.fastgateway", "IDEMPOTENCY_CONFLICT");
    assertThat(fast.send(id, ORDER)).isEqualTo(new Rejected(409, "IDEMPOTENCY_CONFLICT"));

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.fastgateway", "TEMPORARILY_UNAVAILABLE");
    assertThat(fast.send(id, ORDER)).isInstanceOf(NotProcessed.class);
  }

  /** Vazgeçme ve release, {@code TransferWorkflowTest} içindedir. */
  @Test
  void ac64_closedBankIsNotAnUncertainPayment() {
    SERVER.stop();
    try {
      // Önce sorgu: istemci bağlantının koptuğunu onunla öğrenir. Hemen ödeme gitseydi kopan
      // bağlantıya yazılıp belirsiz sayılabilirdi.
      assertThat(fast.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
      assertThat(fast.send(id, ORDER)).isInstanceOf(NotProcessed.class);
    } finally {
      SERVER.start();
    }
  }

  // --- Sorgu ---

  @Test
  void storedAcceptanceIsFoundByTheTransferId() {
    answer =
        GetPaymentResponse.newBuilder().setAccepted(PaymentAccepted.getDefaultInstance()).build();

    assertThat(fast.query(id)).isEqualTo(new DecisionLookup.Accepted());
    assertThat(received)
        .isEqualTo(GetPaymentRequest.newBuilder().setTransferId(id.toString()).build());
  }

  @Test
  void onlyTheAnswerItselfSaysThatThePaymentIsNotRecorded() {
    answer =
        GetPaymentResponse.newBuilder()
            .setNotFound(GetPaymentResponse.NotFound.getDefaultInstance())
            .build();
    assertThat(fast.query(id)).isEqualTo(new DecisionLookup.NotFound());

    failure = FakeGrpcServer.error(NOT_FOUND, "bank.fastgateway", "PAYMENT_NOT_FOUND");
    assertThat(fast.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
  }

  @Test
  void queryWithoutAClearDecisionIsNoAnswer() {
    for (var unclear :
        List.of(
            GetPaymentResponse.newBuilder(),
            GetPaymentResponse.newBuilder()
                .setRejection(PaymentRejection.PAYMENT_REJECTION_UNSPECIFIED),
            GetPaymentResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();
      assertThat(fast.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
    }

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.fastgateway", "TEMPORARILY_UNAVAILABLE");
    assertThat(fast.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);

    connectionBreaks = true;
    assertThat(fast.query(id)).isInstanceOf(DecisionLookup.NoAnswer.class);
  }

  private static final class FakePayments extends PaymentServiceGrpc.PaymentServiceImplBase {
    @Override
    public void sendPayment(
        SendPaymentRequest request, StreamObserver<SendPaymentResponse> response) {
      respond(request, response);
    }

    @Override
    public void getPayment(GetPaymentRequest request, StreamObserver<GetPaymentResponse> response) {
      respond(request, response);
    }

    @SuppressWarnings("unchecked") // Her test, çağırdığı işlemin cevabını ayarlar.
    private static <R> void respond(Object request, StreamObserver<R> response) {
      received = request;
      if (connectionBreaks) {
        SERVER.breakConnections(true);
        return;
      }
      if (failure != null) {
        response.onError(failure);
        return;
      }
      response.onNext((R) answer);
      response.onCompleted();
    }
  }
}
