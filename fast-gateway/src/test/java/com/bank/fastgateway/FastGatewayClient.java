package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class FastGatewayClient {

  static final String SENDER = "TR060006200000000000001001";

  private static final OpenApiContract CONTRACT = OpenApiContract.load("fast-gateway");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  FastGatewayClient(int port) {
    this.port = port;
  }

  Response pay(UUID transferId, String receiverIban, String amount) {
    return pay(transferId.toString(), body(receiverIban, amount));
  }

  private static String body(String receiverIban, String amount) {
    return "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"%s\"}"
        .formatted(SENDER, receiverIban, amount);
  }

  /** Orchestrator gibi, {@code patience} dolunca vazgeçer; o ana dek cevap gelirse test düşer. */
  void payWithoutAnswer(UUID transferId, String receiverIban, Duration patience) {
    var request = paymentRequest(transferId, receiverIban).timeout(patience).build();
    assertThatThrownBy(() -> HTTP.send(request, BodyHandlers.ofString()))
        .isInstanceOf(HttpTimeoutException.class);
  }

  /** Sözleşme doğrulaması yapmaz: cevap vermeyen modun sonu sözleşmede yoktur. */
  Response payAndWaitForever(UUID transferId, String receiverIban) throws Exception {
    var response =
        HTTP.send(paymentRequest(transferId, receiverIban).build(), BodyHandlers.ofString());
    return new Response(response.statusCode(), response.body());
  }

  private HttpRequest.Builder paymentRequest(UUID transferId, String receiverIban) {
    return HttpRequest.newBuilder(uri("/payments/" + transferId))
        .header("Content-Type", "application/json")
        .PUT(BodyPublishers.ofString(body(receiverIban, "100.00")));
  }

  Response pay(String transferId, String body) {
    return exchange(put("/payments/" + transferId, body), "/payments/{transferId}");
  }

  Response find(String transferId) {
    return exchange(get("/payments/" + transferId), "/payments/{transferId}");
  }

  Response setMode(String receiverIban, String mode) {
    return setBehavior(receiverIban, "{\"mode\":\"%s\"}".formatted(mode));
  }

  Response setBehavior(String receiverIban, String body) {
    return exchange(
        put("/simulator/behaviors/" + receiverIban, body), "/simulator/behaviors/{receiverIban}");
  }

  Response setMode(String receiverIban, String mode, int times) {
    return setBehavior(receiverIban, "{\"mode\":\"%s\",\"times\":%d}".formatted(mode, times));
  }

  /** {@code Accept} göndermez; cevap Actuator'ın kendi medya tipiyle gelir. */
  Response health() {
    return exchange(get("/actuator/health"), "/actuator/health");
  }

  private HttpRequest get(String path) {
    return HttpRequest.newBuilder(uri(path)).build();
  }

  private HttpRequest put(String path, String body) {
    return HttpRequest.newBuilder(uri(path))
        .header("Content-Type", "application/json")
        .PUT(BodyPublishers.ofString(body))
        .build();
  }

  private URI uri(String path) {
    return URI.create("http://localhost:%d%s".formatted(port, path));
  }

  private static Response exchange(HttpRequest request, String contractPath) {
    try {
      var response = HTTP.send(request, BodyHandlers.ofString());
      var mediaType = response.headers().firstValue("Content-Type").orElse("").split(";")[0];
      CONTRACT.assertResponse(
          request.method(), contractPath, response.statusCode(), mediaType, response.body());
      return new Response(response.statusCode(), response.body());
    } catch (IOException e) {
      throw new AssertionError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  record Response(int status, String body) {
    String json(String pointer) {
      return JsonMapper.shared().readTree(body).at(pointer).asString();
    }
  }
}
