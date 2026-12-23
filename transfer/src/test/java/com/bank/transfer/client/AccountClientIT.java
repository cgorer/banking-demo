package com.bank.transfer.client;

import static io.grpc.Status.Code.FAILED_PRECONDITION;
import static io.grpc.Status.Code.NOT_FOUND;
import static io.grpc.Status.Code.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.CaptureHoldResponse;
import com.bank.account.v1.CaptureHoldResponse.Captured;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.PlaceHoldResponse;
import com.bank.account.v1.PlaceHoldResponse.Placed;
import com.bank.account.v1.PlaceHoldResponse.Rejection;
import com.bank.account.v1.ReleaseHoldRequest;
import com.bank.account.v1.ReleaseHoldResponse;
import com.bank.account.v1.ReleaseHoldResponse.Released;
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
import java.util.function.Supplier;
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
 * Account'a giden istek ve cevabın anlamı. Hataların sınıfı {@link ParticipantGrpcIT} içindedir.
 */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class AccountClientIT {

  private static final TransferOrder ORDER =
      new TransferOrder(
          new Iban("TR060006200000000000001001"),
          new Iban("TR540006400000000000002001"),
          Amount.parse("100"));

  private static final FakeGrpcServer SERVER = new FakeGrpcServer(new FakeHolds());

  private static volatile Object answer;
  private static volatile StatusRuntimeException failure;
  private static volatile Object received;

  @Autowired AccountClient account;

  private final UUID id = UUID.randomUUID();

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.account.target", SERVER::target);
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

  /** Bloke gönderenin hesabına konur. */
  @Test
  void placedHoldIsSuccessAndTheRequestCarriesTheSender() {
    answer = PlaceHoldResponse.newBuilder().setPlaced(Placed.getDefaultInstance()).build();

    assertThat(account.hold(id, ORDER)).isEqualTo(new Success());

    assertThat(received)
        .isEqualTo(
            PlaceHoldRequest.newBuilder()
                .setTransferId(id.toString())
                .setIban("TR060006200000000000001001")
                .setAmount("100.00")
                .build());
  }

  @ParameterizedTest
  @EnumSource(
      value = Rejection.class,
      names = {"INSUFFICIENT_FUNDS", "ACCOUNT_NOT_FOUND"})
  void rejectionKeepsItsCode(Rejection rejection) {
    answer = PlaceHoldResponse.newBuilder().setRejection(rejection).build();

    assertThat(account.hold(id, ORDER)).isEqualTo(new Rejected(422, rejection.name()));
  }

  @Test
  void captureIsSentForTheTransfer() {
    answer = CaptureHoldResponse.newBuilder().setCaptured(Captured.getDefaultInstance()).build();

    assertThat(account.capture(id)).isEqualTo(new Success());
    assertThat(received)
        .isEqualTo(CaptureHoldRequest.newBuilder().setTransferId(id.toString()).build());
  }

  @Test
  void releaseIsSentForTheTransfer() {
    answer = ReleaseHoldResponse.newBuilder().setReleased(Released.getDefaultInstance()).build();

    assertThat(account.release(id)).isEqualTo(new Success());
    assertThat(received)
        .isEqualTo(ReleaseHoldRequest.newBuilder().setTransferId(id.toString()).build());
  }

  @Test
  void answerWithoutAKnownResultIsUnknown() {
    for (var unclear :
        List.of(
            PlaceHoldResponse.newBuilder(),
            PlaceHoldResponse.newBuilder().setRejection(Rejection.REJECTION_UNSPECIFIED),
            PlaceHoldResponse.newBuilder().setRejectionValue(99))) {
      answer = unclear.build();
      assertThat(account.hold(id, ORDER)).isInstanceOf(Unknown.class);
    }
    answer = CaptureHoldResponse.getDefaultInstance();
    assertThat(account.capture(id)).isInstanceOf(Unknown.class);
    answer = ReleaseHoldResponse.getDefaultInstance();
    assertThat(account.release(id)).isInstanceOf(Unknown.class);
  }

  /** Temporal geçmişindeki sayılar REST'tekilerle aynı kalır (SPEC 19.3.6). */
  @Test
  void refusalOfTheAccountServiceKeepsItsCode() {
    failure = FakeGrpcServer.error(FAILED_PRECONDITION, "bank.account", "HOLD_ALREADY_RELEASED");
    for (var call : allCalls()) {
      assertThat(call.get()).isEqualTo(new Rejected(409, "HOLD_ALREADY_RELEASED"));
    }

    failure = FakeGrpcServer.error(NOT_FOUND, "bank.account", "HOLD_NOT_FOUND");
    assertThat(account.capture(id)).isEqualTo(new Rejected(404, "HOLD_NOT_FOUND"));

    failure = FakeGrpcServer.error(UNAVAILABLE, "bank.account", "TEMPORARILY_UNAVAILABLE");
    for (var call : allCalls()) {
      assertThat(call.get()).isInstanceOf(NotProcessed.class);
    }
  }

  @Test
  void refusalOfAnotherServiceIsUnknown() {
    failure = FakeGrpcServer.error(FAILED_PRECONDITION, "bank.fraud", "HOLD_ALREADY_RELEASED");

    for (var call : allCalls()) {
      assertThat(call.get()).isInstanceOf(Unknown.class);
    }
  }

  private List<Supplier<CallOutcome>> allCalls() {
    return List.of(
        () -> account.hold(id, ORDER), () -> account.capture(id), () -> account.release(id));
  }

  private static final class FakeHolds extends HoldServiceGrpc.HoldServiceImplBase {
    @Override
    public void placeHold(PlaceHoldRequest request, StreamObserver<PlaceHoldResponse> response) {
      respond(request, response);
    }

    @Override
    public void captureHold(
        CaptureHoldRequest request, StreamObserver<CaptureHoldResponse> response) {
      respond(request, response);
    }

    @Override
    public void releaseHold(
        ReleaseHoldRequest request, StreamObserver<ReleaseHoldResponse> response) {
      respond(request, response);
    }

    @SuppressWarnings("unchecked") // Her test, çağırdığı işlemin cevabını ayarlar.
    private static <R> void respond(Object request, StreamObserver<R> response) {
      received = request;
      if (failure != null) {
        response.onError(failure);
        return;
      }
      response.onNext((R) answer);
      response.onCompleted();
    }
  }
}
