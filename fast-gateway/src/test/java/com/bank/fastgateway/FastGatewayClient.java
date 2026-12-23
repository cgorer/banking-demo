package com.bank.fastgateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class FastGatewayClient {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("fast-gateway");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  FastGatewayClient(int port) {
    this.port = port;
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

  /** Sözleşmede olmayan bir adresin durum kodu. */
  int statusOf(String method, String path) {
    var request = HttpRequest.newBuilder(uri(path)).method(method, BodyPublishers.noBody()).build();
    try {
      return HTTP.send(request, BodyHandlers.discarding()).statusCode();
    } catch (IOException e) {
      throw new AssertionError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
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
