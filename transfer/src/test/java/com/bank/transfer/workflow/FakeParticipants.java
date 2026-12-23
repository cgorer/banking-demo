package com.bank.transfer.workflow;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.CaptureHoldResponse;
import com.bank.account.v1.CaptureHoldResponse.Captured;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.PlaceHoldResponse;
import com.bank.account.v1.PlaceHoldResponse.Placed;
import com.bank.account.v1.ReleaseHoldRequest;
import com.bank.account.v1.ReleaseHoldResponse;
import com.bank.account.v1.ReleaseHoldResponse.Released;
import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.transfer.OpenApiContract;
import com.bank.transfer.client.FakeGrpcServer;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ServeEventListener;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Üç katılımcının yerine geçer: {@code fraud} ve {@code account} gRPC, karşı banka WireMock
 * sunucusudur. REST istek ve cevaplarını sözleşmeyle doğrular (AC-38); gRPC'nin biçimini üretilen
 * kod korur.
 */
final class FakeParticipants implements ServeEventListener {

  static final String FRAUD_CHECK = "FraudService/CheckTransfer";
  static final String HOLD = "HoldService/PlaceHold";
  static final String PAYMENT = "PUT /payments/{transferId}";
  static final String QUERY = "GET /payments/{transferId}";
  static final String CAPTURE = "HoldService/CaptureHold";
  static final String RELEASE = "HoldService/ReleaseHold";

  private static final String OUTSIDE_CONTRACT = "X-Outside-Contract";
  private static final String UUID_PATTERN = "[0-9a-f-]{36}";
  private static final Map<String, OpenApiContract> CONTRACTS =
      Map.of("payments", OpenApiContract.load("fast-gateway"));

  private final WireMockServer server =
      new WireMockServer(
          WireMockConfiguration.options()
              .dynamicPort()
              .containerThreads(64) // Bekletilen cevaplar diğer çağrıları tıkamasın.
              .globalTemplating(true)
              .extensions(this));
  private final FakeGrpcServer fraud = new FakeGrpcServer(new FakeFraud());
  private final FakeGrpcServer account = new FakeGrpcServer(new FakeHolds());
  private final Map<String, GrpcAnswer<?>> grpcAnswers = new ConcurrentHashMap<>();
  private final Map<String, Queue<GrpcAnswer<?>>> firstGrpcAnswers = new ConcurrentHashMap<>();
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private final List<Throwable> contractViolations = new CopyOnWriteArrayList<>();
  private volatile Consumer<Call> observer = call -> {};

  /** gRPC ile çağrılan katılımcının bir çağrıya verdiği cevap. */
  interface GrpcAnswer<R> {
    void to(StreamObserver<R> call, FakeGrpcServer server, String errorDomain);
  }

  /**
   * @param operation {@code PUT /payments/{transferId}} ya da {@code HoldService/PlaceHold} gibi
   */
  record Call(String operation, UUID transferId, String body) {}

  void register(DynamicPropertyRegistry registry) {
    server.start();
    registry.add("participants.fast-gateway.base-url", server::baseUrl);
    registry.add("spring.grpc.client.channel.account.target", account::target);
    registry.add("spring.grpc.client.channel.fraud.target", fraud::target);
  }

  void shutdown() {
    server.stop();
    fraud.close();
    account.close();
  }

  /** Her katılımcı her çağrıya olumlu cevap verir. */
  void reset() {
    server.resetAll();
    calls.clear();
    contractViolations.clear();
    observer = call -> {};
    firstGrpcAnswers.clear();
    answer(
        FRAUD_CHECK,
        replies(
            CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build()));
    answer(
        HOLD,
        replies(PlaceHoldResponse.newBuilder().setPlaced(Placed.getDefaultInstance()).build()));
    answer(
        CAPTURE,
        replies(
            CaptureHoldResponse.newBuilder().setCaptured(Captured.getDefaultInstance()).build()));
    answer(
        RELEASE,
        replies(
            ReleaseHoldResponse.newBuilder().setReleased(Released.getDefaultInstance()).build()));
    answer(PAYMENT, success("status", "ACCEPTED"));
    answer(QUERY, problem(404, "PAYMENT_NOT_FOUND"));
  }

  void answer(String operation, GrpcAnswer<?> answer) {
    grpcAnswers.put(operation, answer);
  }

  /** İlk çağrılara sırayla bu cevaplar, sonrakilere önceden ayarlanmış cevap verilir. */
  void answerFirst(String operation, GrpcAnswer<?>... answers) {
    firstGrpcAnswers.put(operation, new ConcurrentLinkedQueue<>(List.of(answers)));
  }

  static <R> GrpcAnswer<R> replies(R answer) {
    return (call, server, errorDomain) -> {
      call.onNext(answer);
      call.onCompleted();
    };
  }

  static GrpcAnswer<?> rejects(CheckTransferResponse.Rejection rejection) {
    return replies(CheckTransferResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> rejects(PlaceHoldResponse.Rejection rejection) {
    return replies(PlaceHoldResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> fails(Status.Code code, String reason) {
    return (call, server, errorDomain) ->
        call.onError(FakeGrpcServer.error(code, errorDomain, reason));
  }

  /** Katılımcı isteği işler, cevabı gönderemeden bağlantı kopar. */
  static GrpcAnswer<?> losesTheAnswer() {
    return (call, server, errorDomain) -> server.breakConnections(true);
  }

  void answer(String operation, ResponseDefinitionBuilder answer) {
    var parts = operation.split(" ");
    var path = parts[1].replace("{transferId}", UUID_PATTERN);
    server.stubFor(request(parts[0], urlPathMatching(path)).willReturn(answer));
  }

  /** İlk çağrılara sırayla bu cevaplar, sonrakilere önceden ayarlanmış cevap verilir. */
  void answerFirst(String operation, ResponseDefinitionBuilder... answers) {
    var parts = operation.split(" ");
    var path = parts[1].replace("{transferId}", UUID_PATTERN);
    for (var i = 0; i < answers.length; i++) {
      server.stubFor(
          request(parts[0], urlPathMatching(path))
              .inScenario(operation)
              .whenScenarioStateIs(i == 0 ? Scenario.STARTED : "çağrı " + i)
              .willSetStateTo("çağrı " + (i + 1))
              .willReturn(answers[i]));
    }
  }

  static ResponseDefinitionBuilder success(String field, String value) {
    return aResponse()
        .withHeader("Content-Type", "application/json")
        .withBody(
            "{\"transferId\":\"{{request.pathSegments.[1]}}\",\"%s\":\"%s\"}"
                .formatted(field, value));
  }

  static ResponseDefinitionBuilder problem(int status, String code) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/problem+json")
        .withBody("{\"title\":\"Hata\",\"status\":%d,\"code\":\"%s\"}".formatted(status, code));
  }

  /** Araya giren bir proxy'nin ürettiği gibi, sözleşmede olmayan cevap. */
  static ResponseDefinitionBuilder outsideContract(int status) {
    return aResponse().withStatus(status).withHeader(OUTSIDE_CONTRACT, "true").withBody("<html>");
  }

  /** Çağrı katılımcıya ulaştığında, cevap dönmeden önce çalışır. */
  void onCall(Consumer<Call> observer) {
    this.observer = observer;
  }

  List<String> callsFor(UUID transferId) {
    assertThat(contractViolations).isEmpty();
    return calls.stream()
        .filter(call -> call.transferId().equals(transferId))
        .map(Call::operation)
        .toList();
  }

  @Override
  public String getName() {
    return "fake-participants";
  }

  @Override
  public void beforeResponseSent(ServeEvent event, Parameters parameters) {
    var request = event.getRequest();
    var segments = request.getUrl().split("/");
    var path = request.getUrl().replaceFirst(UUID_PATTERN, "{transferId}");
    var method = request.getMethod().getName();
    var call =
        new Call(method + " " + path, UUID.fromString(segments[2]), request.getBodyAsString());
    calls.add(call);
    try {
      var contract = CONTRACTS.get(segments[1]);
      if (method.equals("PUT")) {
        contract.assertRequest(method, path, request.getBodyAsString());
      }
      if (event.getResponseDefinition().getFault() != null) {
        return;
      }
      var response = event.getResponse();
      if (response.getHeaders().getHeader(OUTSIDE_CONTRACT).isPresent()) {
        return;
      }
      contract.assertResponse(
          method, path, response.getStatus(), response.getMimeType(), response.getBodyAsString());
    } catch (Throwable e) {
      contractViolations.add(e);
    } finally {
      observer.accept(call);
    }
  }

  @SuppressWarnings("unchecked") // Cevabın türünü, ayarlandığı işlem belirler.
  private <R> void respond(
      String operation,
      String transferId,
      Object request,
      StreamObserver<R> response,
      FakeGrpcServer server,
      String errorDomain) {
    // Çağıran ölmüşse geç kalan cevap hata sayılmaz.
    ((ServerCallStreamObserver<R>) response).setOnCancelHandler(() -> {});
    var call = new Call(operation, UUID.fromString(transferId), request.toString());
    calls.add(call);
    var queued = firstGrpcAnswers.get(operation);
    var first = queued == null ? null : queued.poll();
    observer.accept(call);
    var answer = (GrpcAnswer<R>) (first == null ? grpcAnswers.get(operation) : first);
    answer.to(response, server, errorDomain);
  }

  private final class FakeFraud extends FraudServiceGrpc.FraudServiceImplBase {
    @Override
    public void checkTransfer(
        CheckTransferRequest request, StreamObserver<CheckTransferResponse> response) {
      respond(FRAUD_CHECK, request.getTransferId(), request, response, fraud, "bank.fraud");
    }
  }

  private final class FakeHolds extends HoldServiceGrpc.HoldServiceImplBase {
    @Override
    public void placeHold(PlaceHoldRequest request, StreamObserver<PlaceHoldResponse> response) {
      respond(HOLD, request.getTransferId(), request, response, account, "bank.account");
    }

    @Override
    public void captureHold(
        CaptureHoldRequest request, StreamObserver<CaptureHoldResponse> response) {
      respond(CAPTURE, request.getTransferId(), request, response, account, "bank.account");
    }

    @Override
    public void releaseHold(
        ReleaseHoldRequest request, StreamObserver<ReleaseHoldResponse> response) {
      respond(RELEASE, request.getTransferId(), request, response, account, "bank.account");
    }
  }
}
