package com.bank.transfer.workflow;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.CheckTransferResponse.Rejection;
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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Üç katılımcının yerine geçer: {@code fraud} gRPC, diğerleri tek WireMock sunucusu. REST istek ve
 * cevaplarını sözleşmeyle doğrular (AC-38); gRPC'nin biçimini üretilen kod korur.
 */
final class FakeParticipants implements ServeEventListener {

  static final String FRAUD_CHECK = "FraudService/CheckTransfer";
  static final String HOLD = "PUT /holds/{transferId}";
  static final String PAYMENT = "PUT /payments/{transferId}";
  static final String QUERY = "GET /payments/{transferId}";
  static final String CAPTURE = "POST /holds/{transferId}/capture";
  static final String RELEASE = "POST /holds/{transferId}/release";

  private static final String OUTSIDE_CONTRACT = "X-Outside-Contract";
  private static final String UUID_PATTERN = "[0-9a-f-]{36}";
  private static final Map<String, OpenApiContract> CONTRACTS =
      Map.of(
          "holds", OpenApiContract.load("account"),
          "payments", OpenApiContract.load("fast-gateway"));

  private final WireMockServer server =
      new WireMockServer(
          WireMockConfiguration.options()
              .dynamicPort()
              .containerThreads(64) // Bekletilen cevaplar diğer çağrıları tıkamasın.
              .globalTemplating(true)
              .extensions(this));
  private final FakeGrpcServer fraud = new FakeGrpcServer(new FakeFraud());
  private final Queue<FraudAnswer> firstFraudAnswers = new ConcurrentLinkedQueue<>();
  private volatile FraudAnswer fraudAnswer = APPROVED;
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private final List<Throwable> contractViolations = new CopyOnWriteArrayList<>();
  private volatile Consumer<Call> observer = call -> {};

  static final FraudAnswer APPROVED =
      call -> {
        call.onNext(
            CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build());
        call.onCompleted();
      };

  /** Fraud'un bir çağrıya verdiği cevap. */
  interface FraudAnswer {
    void to(StreamObserver<CheckTransferResponse> call);
  }

  /**
   * @param operation {@code PUT /holds/{transferId}} gibi
   */
  record Call(String operation, UUID transferId, String body) {}

  void register(DynamicPropertyRegistry registry) {
    server.start();
    for (var name : List.of("account", "fast-gateway")) {
      registry.add("participants." + name + ".base-url", server::baseUrl);
    }
    registry.add("spring.grpc.client.channel.fraud.target", fraud::target);
  }

  void shutdown() {
    server.stop();
    fraud.close();
  }

  /** Her katılımcı her çağrıya olumlu cevap verir. */
  void reset() {
    server.resetAll();
    calls.clear();
    contractViolations.clear();
    observer = call -> {};
    firstFraudAnswers.clear();
    fraudAnswer = APPROVED;
    answer(HOLD, success("state", "HELD"));
    answer(PAYMENT, success("status", "ACCEPTED"));
    answer(QUERY, problem(404, "PAYMENT_NOT_FOUND"));
    answer(CAPTURE, success("state", "CAPTURED"));
    answer(RELEASE, success("state", "RELEASED"));
  }

  void answerFraud(FraudAnswer answer) {
    fraudAnswer = answer;
  }

  /** İlk çağrılara sırayla bu cevaplar, sonrakilere önceden ayarlanmış cevap verilir. */
  void answerFraudFirst(FraudAnswer... answers) {
    firstFraudAnswers.addAll(List.of(answers));
  }

  static FraudAnswer fraudRejects(Rejection rejection) {
    return call -> {
      call.onNext(CheckTransferResponse.newBuilder().setRejection(rejection).build());
      call.onCompleted();
    };
  }

  static FraudAnswer fraudFails(Status.Code code, String reason) {
    return call -> call.onError(FakeGrpcServer.error(code, "bank.fraud", reason));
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

  private final class FakeFraud extends FraudServiceGrpc.FraudServiceImplBase {
    @Override
    public void checkTransfer(
        CheckTransferRequest request, StreamObserver<CheckTransferResponse> response) {
      // Çağıran ölmüşse geç kalan cevap hata sayılmaz.
      ((ServerCallStreamObserver<CheckTransferResponse>) response).setOnCancelHandler(() -> {});
      var call =
          new Call(FRAUD_CHECK, UUID.fromString(request.getTransferId()), request.toString());
      calls.add(call);
      var first = firstFraudAnswers.poll();
      observer.accept(call);
      (first == null ? fraudAnswer : first).to(response);
    }
  }
}
