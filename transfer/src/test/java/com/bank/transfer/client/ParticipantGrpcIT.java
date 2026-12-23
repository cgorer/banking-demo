package com.bank.transfer.client;

import static io.grpc.Status.Code.FAILED_PRECONDITION;
import static io.grpc.Status.Code.INTERNAL;
import static io.grpc.Status.Code.INVALID_ARGUMENT;
import static io.grpc.Status.Code.NOT_FOUND;
import static io.grpc.Status.Code.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fastgateway.v1.PaymentAccepted;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.SendPaymentRequest;
import com.bank.fastgateway.v1.SendPaymentResponse;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * SPEC 19.3.3 tablosu, gerçek ağ bağlantısıyla. Bellek içi gRPC taşıması bağlantı hatalarını
 * üretmediği için kullanılmaz. Kanalları uygulamadaki ayarlarla Spring kurar.
 */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class ParticipantGrpcIT {

  private static final String DOMAIN = "bank.fastgateway";
  private static final Duration CONNECT_TIMEOUT = Duration.ofMillis(500);
  private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(1);
  private static final Duration DEADLINE = CONNECT_TIMEOUT.plus(RESPONSE_TIMEOUT);

  private final AtomicInteger handled = new AtomicInteger();
  private volatile Consumer<StreamObserver<SendPaymentResponse>> behavior = this::accept;
  private final FakeGrpcServer fast = new FakeGrpcServer(new FakePayments());
  private final List<ManagedChannel> channels = new ArrayList<>();
  private ParticipantGrpc client;

  @Autowired GrpcChannelFactory channelFactory;

  @DynamicPropertySource
  static void timeouts(DynamicPropertyRegistry registry) {
    registry.add("participants.connect-timeout", () -> CONNECT_TIMEOUT);
    for (var name : List.of("account", "fraud", "fast-gateway")) {
      registry.add("participants." + name + ".base-url", () -> "http://localhost:1");
      registry.add("participants." + name + ".response-timeout", () -> RESPONSE_TIMEOUT);
    }
  }

  @BeforeEach
  void connect() {
    client = clientOf(fast.target());
  }

  @AfterEach
  void stop() {
    channels.forEach(ManagedChannel::shutdownNow);
    fast.close();
  }

  // --- 1 ve 2: OK cevabı ---

  @Test
  void ac62_acceptedIsSuccess() {
    assertThat(send(client)).isEqualTo(new Success());
  }

  @ParameterizedTest
  @EnumSource(
      value = PaymentRejection.class,
      names = {"RECEIVER_ACCOUNT_CLOSED", "FAST_REJECTED"})
  void ac62_knownRejectionIsRejected(PaymentRejection rejection) {
    behavior = answer(SendPaymentResponse.newBuilder().setRejection(rejection));

    assertThat(send(client)).isEqualTo(new Rejected(422, rejection.name()));
  }

  @Test
  void answerWithoutAClearResultIsUnknown() {
    behavior = answer(SendPaymentResponse.newBuilder());
    assertThat(send(client)).isInstanceOf(Unknown.class);

    behavior =
        answer(
            SendPaymentResponse.newBuilder()
                .setRejection(PaymentRejection.PAYMENT_REJECTION_UNSPECIFIED));
    assertThat(send(client)).isInstanceOf(Unknown.class);

    behavior = answer(SendPaymentResponse.newBuilder().setRejectionValue(99));
    assertThat(send(client)).isInstanceOf(Unknown.class);
  }

  // --- 3 ve 4: ayrıntılı hata ---

  @Test
  void ac62_unavailableWithTheContractReasonIsNotProcessed() {
    behavior = fail(UNAVAILABLE, DOMAIN, "TEMPORARILY_UNAVAILABLE");

    assertThat(send(client)).isInstanceOf(NotProcessed.class);
  }

  @ParameterizedTest
  @CsvSource({
    "INVALID_ARGUMENT, 400, INVALID_REQUEST",
    "NOT_FOUND, 404, HOLD_NOT_FOUND",
    "FAILED_PRECONDITION, 409, IDEMPOTENCY_CONFLICT"
  })
  void ac62_refusalWithAReasonIsRejected(Status.Code code, int status, String reason) {
    behavior = fail(code, DOMAIN, reason);

    assertThat(send(client)).isEqualTo(new Rejected(status, reason));
  }

  @Test
  void reasonThatIsNotFromTheContractIsUnknown() {
    behavior = fail(UNAVAILABLE, DOMAIN, "OVERLOADED");
    assertThat(send(client)).isInstanceOf(Unknown.class);

    behavior = fail(UNAVAILABLE, "proxy.example", "TEMPORARILY_UNAVAILABLE");
    assertThat(send(client)).isInstanceOf(Unknown.class);

    behavior = fail(INTERNAL, DOMAIN, "TEMPORARILY_UNAVAILABLE");
    assertThat(send(client)).isInstanceOf(Unknown.class);

    for (var code : new Status.Code[] {INVALID_ARGUMENT, NOT_FOUND, FAILED_PRECONDITION}) {
      behavior = fail(code, "proxy.example", "INVALID_REQUEST");
      assertThat(send(client)).isInstanceOf(Unknown.class);
      behavior = fail(code, DOMAIN, "");
      assertThat(send(client)).isInstanceOf(Unknown.class);
    }
  }

  // --- 5: bağlantı hiç kurulamadı ---

  @Test
  void ac62_refusedConnectionIsNotProcessed() {
    fast.stop();

    assertThat(send(client)).isInstanceOf(NotProcessed.class);
    assertThat(send(client)).isInstanceOf(NotProcessed.class);
    assertThat(handled).hasValue(0);
  }

  /** Yönlendirilemeyen adres. */
  @Test
  void ac62_connectTimeoutIsNotProcessed() {
    assertThat(send(clientOf("dns:///10.255.255.1:9382"))).isInstanceOf(NotProcessed.class);
  }

  /** Compose'da durdurulan servisin adı da çözülmez. */
  @Test
  void ac62_unresolvedNameIsNotProcessed() {
    assertThat(send(clientOf("dns:///fast-gateway.invalid:9382"))).isInstanceOf(NotProcessed.class);
  }

  // --- 6: diğer her şey ---

  @ParameterizedTest
  @EnumSource(value = Status.Code.class, mode = Mode.EXCLUDE, names = "OK")
  void ac67_codeWithoutADetailIsUnknown(Status.Code code) {
    behavior = call -> call.onError(code.toStatus().asRuntimeException());

    assertThat(send(client)).isInstanceOf(Unknown.class);
    assertThat(handled).hasValue(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void ac62_connectionLostAfterProcessingIsUnknown(boolean reset) {
    behavior = call -> fast.breakConnections(reset);

    assertThat(send(client)).isInstanceOf(Unknown.class);
    assertThat(handled).hasValue(1);
  }

  @Test
  void ac62_serverShutDownDuringTheCallIsUnknown() {
    behavior = call -> fast.shutdownDuringCall();

    assertThat(send(client)).isInstanceOf(Unknown.class);
    assertThat(handled).hasValue(1);
  }

  @Test
  @Timeout(10)
  void ac62_silentServerIsUnknownWithinTheDeadline() {
    behavior = call -> {};

    var startedAt = System.nanoTime();
    var outcome = send(client);

    assertThat(outcome).isInstanceOf(Unknown.class);
    assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
        .isBetween(RESPONSE_TIMEOUT, DEADLINE.plusSeconds(1));
    assertThat(handled).hasValue(1);
  }

  // --- Gizli tekrar yok (SPEC 4.4) ---

  @Test
  void refusedRequestIsNeverSentAgainBehindOurBack() throws IOException {
    try (var refusing = new RefusingHttp2Server()) {
      assertThat(send(clientOf(refusing.target()))).isInstanceOf(Unknown.class);
      assertThat(refusing.requests()).isEqualTo(1);
    }
  }

  // --- Yeniden bağlanma ---

  @Test
  void ac65_firstCallAfterAnOutageReachesTheServer() throws InterruptedException {
    assertThat(send(client)).isEqualTo(new Success());
    fast.stop();
    var outageEnds = System.nanoTime() + outage().toNanos();
    while (System.nanoTime() < outageEnds) {
      assertThat(send(client)).isNotInstanceOf(Success.class);
      Thread.sleep(200);
    }

    fast.start();

    assertThat(send(client)).isEqualTo(new Success());
  }

  /** Bekleme aralığının büyümesine yeter; AC-65'teki 1 dakika elle {@code -Doutage=60} ile. */
  private static Duration outage() {
    return Duration.ofSeconds(Integer.getInteger("outage", 5));
  }

  // --- Yardımcılar ---

  private ParticipantGrpc clientOf(String target) {
    var channel = channelFactory.createChannel(target);
    channels.add(channel);
    return new ParticipantGrpc(channel, DOMAIN, CONNECT_TIMEOUT, RESPONSE_TIMEOUT);
  }

  private static CallOutcome send(ParticipantGrpc participant) {
    return participant.call(
        UUID.randomUUID(),
        PaymentServiceGrpc.getSendPaymentMethod(),
        SendPaymentRequest.newBuilder().setAmount("100.00").build(),
        response ->
            switch (response.getResultCase()) {
              case ACCEPTED -> new Success();
              case REJECTION -> GrpcOutcomeClassifier.classifyRejection(response.getRejection());
              case RESULT_NOT_SET -> GrpcOutcomeClassifier.noResult();
            });
  }

  private void accept(StreamObserver<SendPaymentResponse> call) {
    answer(SendPaymentResponse.newBuilder().setAccepted(PaymentAccepted.getDefaultInstance()))
        .accept(call);
  }

  private static Consumer<StreamObserver<SendPaymentResponse>> answer(
      SendPaymentResponse.Builder response) {
    return call -> {
      call.onNext(response.build());
      call.onCompleted();
    };
  }

  private static Consumer<StreamObserver<SendPaymentResponse>> fail(
      Status.Code code, String domain, String reason) {
    return call -> call.onError(FakeGrpcServer.error(code, domain, reason));
  }

  private final class FakePayments extends PaymentServiceGrpc.PaymentServiceImplBase {
    @Override
    public void sendPayment(
        SendPaymentRequest request, StreamObserver<SendPaymentResponse> response) {
      handled.incrementAndGet();
      behavior.accept(response);
    }
  }
}
