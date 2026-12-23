package com.bank.transfer.workflow;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.bank.transfer.OpenApiContract;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ServeEventListener;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Dört katılımcının yerine geçen tek WireMock sunucusu. Kendisine gelen istekleri ve verdiği
 * cevapları sözleşmeyle doğrular (AC-38).
 */
final class FakeParticipants implements ServeEventListener {

  static final String FRAUD_CHECK = "PUT /fraud-checks/{transferId}";
  static final String HOLD = "PUT /holds/{transferId}";
  static final String PAYMENT = "PUT /payments/{transferId}";
  static final String QUERY = "GET /payments/{transferId}";
  static final String CAPTURE = "POST /holds/{transferId}/capture";
  static final String RELEASE = "POST /holds/{transferId}/release";
  static final String NOTIFICATION = "PUT /notifications/{transferId}";

  private static final String OUTSIDE_CONTRACT = "X-Outside-Contract";
  private static final String UUID_PATTERN = "[0-9a-f-]{36}";
  private static final Map<String, OpenApiContract> CONTRACTS =
      Map.of(
          "fraud-checks", OpenApiContract.load("fraud"),
          "holds", OpenApiContract.load("account"),
          "payments", OpenApiContract.load("fast-gateway"),
          "notifications", OpenApiContract.load("notification"));

  private final WireMockServer server =
      new WireMockServer(
          WireMockConfiguration.options()
              .dynamicPort()
              .containerThreads(64) // Bekletilen cevaplar diğer çağrıları tıkamasın.
              .globalTemplating(true)
              .extensions(this));
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private final List<Throwable> contractViolations = new CopyOnWriteArrayList<>();
  private volatile Consumer<Call> observer = call -> {};

  /**
   * @param operation {@code PUT /holds/{transferId}} gibi
   */
  record Call(String operation, UUID transferId, String body) {}

  void register(DynamicPropertyRegistry registry) {
    server.start();
    for (var name : List.of("account", "fraud", "fast-gateway", "notification")) {
      registry.add("participants." + name + ".base-url", server::baseUrl);
    }
  }

  void shutdown() {
    server.stop();
  }

  /** Her katılımcı her çağrıya olumlu cevap verir. */
  void reset() {
    server.resetAll();
    calls.clear();
    contractViolations.clear();
    observer = call -> {};
    answer(FRAUD_CHECK, success("decision", "APPROVED"));
    answer(HOLD, success("state", "HELD"));
    answer(PAYMENT, success("status", "ACCEPTED"));
    answer(QUERY, problem(404, "PAYMENT_NOT_FOUND"));
    answer(CAPTURE, success("state", "CAPTURED"));
    answer(RELEASE, success("state", "RELEASED"));
    answer(NOTIFICATION, success("status", "SENT"));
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
}
