package com.bank.transfer.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.bank.transfer.OpenApiContract;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.NotificationStatus;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.domain.TransferStatus;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Katılımcıların yerine WireMock geçer; istek ve taklit cevaplar sözleşmeyle doğrulanır. */
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class ParticipantClientIT {

  private static final WireMockServer PARTICIPANT =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(1);
  private static final String PROBLEM = "application/problem+json";

  private static final TransferOrder ORDER =
      new TransferOrder(
          new Iban("TR060006200000000000001001"),
          new Iban("TR540006400000000000002001"),
          Amount.parse("100"));

  @Autowired FraudClient fraud;
  @Autowired AccountClient account;
  @Autowired FastGatewayClient fast;
  @Autowired NotificationClient notification;

  private final UUID id = UUID.randomUUID();

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    PARTICIPANT.start();
    registry.add("participants.connect-timeout", () -> "500ms");
    for (var name : List.of("account", "fraud", "fast-gateway", "notification")) {
      registry.add("participants." + name + ".base-url", PARTICIPANT::baseUrl);
      registry.add("participants." + name + ".response-timeout", () -> RESPONSE_TIMEOUT);
    }
  }

  @AfterAll
  static void stop() {
    PARTICIPANT.stop();
  }

  @BeforeEach
  void reset() {
    PARTICIPANT.resetAll();
  }

  // --- Sözleşme: her işlemin isteği ve cevapları ---

  @Test
  void ac38_fraudCheck() {
    var op = new Operation("fraud", "PUT", "/fraud-checks/{transferId}");

    op.answers(200, body("decision", "APPROVED"));
    assertThat(fraud.check(id, ORDER)).isEqualTo(new Success());
    op.assertSentRequest("{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}");

    op.rejects(422, "FRAUD_LIMIT_EXCEEDED");
    assertThat(fraud.check(id, ORDER)).isEqualTo(new Rejected(422, "FRAUD_LIMIT_EXCEEDED"));
  }

  @Test
  void ac38_hold() {
    var op = new Operation("account", "PUT", "/holds/{transferId}");

    op.answers(200, body("state", "HELD"));
    assertThat(account.hold(id, ORDER)).isEqualTo(new Success());
    op.assertSentRequest("{\"iban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}");

    op.rejects(422, "INSUFFICIENT_FUNDS");
    assertThat(account.hold(id, ORDER)).isEqualTo(new Rejected(422, "INSUFFICIENT_FUNDS"));
    op.rejects(409, "HOLD_ALREADY_RELEASED");
    assertThat(account.hold(id, ORDER)).isEqualTo(new Rejected(409, "HOLD_ALREADY_RELEASED"));
  }

  @Test
  void ac38_capture() {
    var op = new Operation("account", "POST", "/holds/{transferId}/capture");

    op.answers(200, body("state", "CAPTURED"));
    assertThat(account.capture(id)).isEqualTo(new Success());
    op.assertSentRequest("");

    op.rejects(409, "HOLD_ALREADY_RELEASED");
    assertThat(account.capture(id)).isEqualTo(new Rejected(409, "HOLD_ALREADY_RELEASED"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"RELEASED", "REJECTED"})
  void ac38_release(String state) {
    var op = new Operation("account", "POST", "/holds/{transferId}/release");

    op.answers(200, body("state", state));
    assertThat(account.release(id)).isEqualTo(new Success());
    op.assertSentRequest("");

    op.rejects(409, "HOLD_ALREADY_CAPTURED");
    assertThat(account.release(id)).isEqualTo(new Rejected(409, "HOLD_ALREADY_CAPTURED"));
  }

  @Test
  void ac38_payment() {
    var op = new Operation("fast-gateway", "PUT", "/payments/{transferId}");

    op.answers(200, body("status", "ACCEPTED"));
    assertThat(fast.send(id, ORDER)).isEqualTo(new Success());
    op.assertSentRequest(
        "{\"senderIban\":\"TR060006200000000000001001\","
            + "\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}");

    op.rejects(422, "RECEIVER_ACCOUNT_CLOSED");
    assertThat(fast.send(id, ORDER)).isEqualTo(new Rejected(422, "RECEIVER_ACCOUNT_CLOSED"));
    op.rejects(503, "TEMPORARILY_UNAVAILABLE");
    assertThat(fast.send(id, ORDER)).isInstanceOf(NotProcessed.class);
  }

  @ParameterizedTest
  @CsvSource({"COMPLETED,", "REJECTED,INSUFFICIENT_FUNDS", "FAILED,FAST_UNAVAILABLE"})
  void ac38_notification(TransferStatus status, FailureCode failureCode) {
    var op = new Operation("notification", "PUT", "/notifications/{transferId}");
    op.answers(200, body("status", "SENT"));

    var outcome = notification.send(transfer(status, failureCode));

    assertThat(outcome).isEqualTo(new Success());
    op.assertSentRequest(
        ("{\"senderIban\":\"TR060006200000000000001001\","
                + "\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\","
                + "\"outcome\":\"%s\",\"failureCode\":%s}")
            .formatted(status, failureCode == null ? "null" : "\"" + failureCode + "\""));
  }

  @Test
  void pendingTransferIsNeverNotified() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> notification.send(transfer(TransferStatus.PENDING, null)));
    assertThat(received()).isZero();
  }

  // --- FAST sorgusu ---

  @Test
  void ac38_paymentQuery() {
    var op = new Operation("fast-gateway", "GET", "/payments/{transferId}");

    op.answers(200, body("status", "ACCEPTED"));
    assertThat(fast.query(id)).isEqualTo(new PaymentLookup.Accepted());

    op.answers(
        200,
        "{\"transferId\":\"%s\",\"status\":\"REJECTED\",\"rejectionCode\":\"FAST_REJECTED\"}"
            .formatted(id));
    assertThat(fast.query(id)).isEqualTo(new PaymentLookup.Rejected("FAST_REJECTED"));

    op.rejects(404, "PAYMENT_NOT_FOUND");
    assertThat(fast.query(id)).isEqualTo(new PaymentLookup.NotFound());

    op.rejects(503, "TEMPORARILY_UNAVAILABLE");
    assertThat(fast.query(id)).isInstanceOf(PaymentLookup.NoAnswer.class);
  }

  @Test
  void queryWithoutAClearDecisionIsNoAnswer() {
    List<ResponseDefinitionBuilder> answers =
        List.of(
            json(200, "{\"transferId\":\"%s\",\"status\":\"REJECTED\"}".formatted(id)),
            json(200, "{\"transferId\":\"%s\",\"status\":\"PENDING\"}".formatted(id)),
            json(200, bodyFor(UUID.randomUUID(), "status", "ACCEPTED")),
            json(200, "not json"),
            aResponse().withStatus(404),
            problem(400, "INVALID_REQUEST"),
            aResponse().withStatus(500),
            aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER),
            slow());

    for (var answer : answers) {
      participantAnswers(answer);
      assertThat(fast.query(id)).isInstanceOf(PaymentLookup.NoAnswer.class);
    }
  }

  // --- Sınıflandırma (SPEC 4.1) ---

  @Test
  void refusedConnectionIsNotProcessed() throws IOException {
    // Port tutulur ama dinlenmez; bırakılsaydı arada başka bir sunucu alıp cevap verebilirdi.
    try (var socket = new Socket()) {
      socket.bind(new InetSocketAddress(0));

      var outcome = fastAt("http://localhost:" + socket.getLocalPort()).send(id, ORDER);

      assertThat(outcome).isInstanceOf(NotProcessed.class);
    }
  }

  /** Yönlendirilemeyen adres; ağdan bağımsız hali {@link OutcomeClassifierTest}. */
  @Test
  void connectTimeoutIsNotProcessed() {
    var outcome = fastAt("http://10.255.255.1").send(id, ORDER);

    assertThat(outcome).isInstanceOf(NotProcessed.class);
  }

  @Test
  void responseTimeoutIsUnknown() {
    participantAnswers(slow());

    assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
  }

  @Test
  void responseThatStallsInTheBodyIsUnknownAndDoesNotBlock() {
    participantAnswers(json(200, body("status", "ACCEPTED")).withChunkedDribbleDelay(5, 10_000));

    var startedAt = System.nanoTime();
    var outcome = fast.send(id, ORDER);

    assertThat(outcome).isInstanceOf(Unknown.class);
    assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
        .isLessThan(RESPONSE_TIMEOUT.multipliedBy(3));
  }

  @ParameterizedTest
  @EnumSource(Fault.class)
  void brokenConnectionIsUnknown(Fault fault) {
    participantAnswers(aResponse().withFault(fault));

    assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 307, 408, 500, 502, 503, 504})
  void ac19_statusWithoutAGuaranteeIsUnknown(int status) {
    participantAnswers(aResponse().withStatus(status).withHeader("Location", "/elsewhere"));

    assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
    assertThat(received()).isEqualTo(1);
  }

  @Test
  void ac19_only503WithTheContractCodeIsNotProcessed() {
    var contractBody = "{\"title\":\"t\",\"status\":503,\"code\":\"TEMPORARILY_UNAVAILABLE\"}";

    participantAnswers(problem(503, "TEMPORARILY_UNAVAILABLE"));
    assertThat(fast.send(id, ORDER)).isInstanceOf(NotProcessed.class);

    for (var answer :
        List.of(
            problem(503, "OVERLOADED"),
            json(503, contractBody),
            aResponse().withStatus(503).withHeader("Content-Type", PROBLEM).withBody("<html>"),
            problem(500, "TEMPORARILY_UNAVAILABLE"),
            problem(408, "TEMPORARILY_UNAVAILABLE"))) {
      participantAnswers(answer);
      assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
    }
  }

  @Test
  void unreadableOrUnexpectedSuccessIsUnknown() {
    for (var answer :
        List.of(
            aResponse().withStatus(200),
            aResponse().withStatus(204),
            json(200, "not json"),
            json(200, "[]"),
            json(200, "{}"),
            json(200, body("status", "PENDING")),
            json(200, bodyFor(UUID.randomUUID(), "status", "ACCEPTED")))) {
      participantAnswers(answer);
      assertThat(fast.send(id, ORDER)).isInstanceOf(Unknown.class);
    }
  }

  @Test
  void rejectionWithoutAReadableCodeKeepsTheStatus() {
    participantAnswers(aResponse().withStatus(404).withBody("<html>Not Found</html>"));
    assertThat(fast.send(id, ORDER)).isEqualTo(new Rejected(404, "HTTP_404"));

    participantAnswers(json(422, "{\"code\":\"RECEIVER_ACCOUNT_CLOSED\"}"));
    assertThat(fast.send(id, ORDER)).isEqualTo(new Rejected(422, "HTTP_422"));
  }

  // --- Gizli tekrar yok (SPEC 4.4) ---

  @Test
  void brokenConnectionIsNeverRetriedBehindOurBack() {
    var faults = List.of(Fault.CONNECTION_RESET_BY_PEER, Fault.EMPTY_RESPONSE);
    List<Supplier<Object>> calls =
        List.of(() -> fast.query(id), () -> fast.send(id, ORDER), () -> account.capture(id));

    for (var fault : faults) {
      for (var call : calls) {
        PARTICIPANT.resetAll();
        participantAnswers(aResponse().withFault(fault));

        call.get();

        assertThat(received()).isEqualTo(1);
      }
    }
  }

  // --- Yardımcılar ---

  /** Sözleşmedeki bir işlem; taklit cevap şemaya uymuyorsa test düşer. */
  private final class Operation {

    private final OpenApiContract contract;
    private final String method;
    private final String path;

    Operation(String service, String method, String path) {
      this.contract = OpenApiContract.load(service);
      this.method = method;
      this.path = path;
    }

    void answers(int status, String body) {
      contract.assertResponse(method, path, status, "application/json", body);
      participantAnswers(json(status, body));
    }

    void rejects(int status, String code) {
      contract.assertResponse(method, path, status, PROBLEM, problemBody(status, code));
      participantAnswers(problem(status, code));
    }

    void assertSentRequest(String expectedBody) {
      var request = PARTICIPANT.getAllServeEvents().getFirst().getRequest();
      assertThat(request.getMethod().getName()).isEqualTo(method);
      assertThat(request.getUrl()).isEqualTo(path.replace("{transferId}", id.toString()));
      assertThat(request.getBodyAsString()).isEqualTo(expectedBody);
      if (!expectedBody.isEmpty()) {
        contract.assertRequest(method, path, request.getBodyAsString());
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
      }
    }
  }

  private static void participantAnswers(ResponseDefinitionBuilder answer) {
    PARTICIPANT.stubFor(any(anyUrl()).willReturn(answer));
  }

  private static int received() {
    return PARTICIPANT.getAllServeEvents().size();
  }

  private String body(String field, String value) {
    return bodyFor(id, field, value);
  }

  private static String bodyFor(UUID transferId, String field, String value) {
    return "{\"transferId\":\"%s\",\"%s\":\"%s\"}".formatted(transferId, field, value);
  }

  private static String problemBody(int status, String code) {
    return "{\"title\":\"Hata\",\"status\":%d,\"code\":\"%s\"}".formatted(status, code);
  }

  private static ResponseDefinitionBuilder json(int status, String body) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/json")
        .withBody(body);
  }

  private static ResponseDefinitionBuilder problem(int status, String code) {
    return json(status, problemBody(status, code)).withHeader("Content-Type", PROBLEM);
  }

  private ResponseDefinitionBuilder slow() {
    return json(200, body("status", "ACCEPTED"))
        .withFixedDelay((int) RESPONSE_TIMEOUT.multipliedBy(2).toMillis());
  }

  private static FastGatewayClient fastAt(String baseUrl) {
    var endpoint = new ParticipantProperties.Endpoint(baseUrl, RESPONSE_TIMEOUT);
    var properties =
        new ParticipantProperties(Duration.ofMillis(500), endpoint, endpoint, endpoint, endpoint);
    var config = new ParticipantConfig();
    return config.fastGatewayClient(config.participantHttpClient(properties), properties);
  }

  private Transfer transfer(TransferStatus status, FailureCode failureCode) {
    return new Transfer(id, ORDER, status, failureCode, NotificationStatus.PENDING, false);
  }
}
