package com.bank.transfer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class TransferClient {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("transfer");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  TransferClient(int port) {
    this.port = port;
  }

  Response create(String idempotencyKey, String senderIban, String receiverIban, String amount) {
    return send(
        idempotencyKey,
        "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"%s\"}"
            .formatted(senderIban, receiverIban, amount));
  }

  /** {@code idempotencyKey} null ise başlık hiç gönderilmez. */
  Response send(String idempotencyKey, String body) {
    var request =
        HttpRequest.newBuilder(uri("/transfers"))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body));
    if (idempotencyKey != null) {
      request.header("Idempotency-Key", idempotencyKey);
    }
    return exchange(request.build(), "/transfers");
  }

  Response get(String transferId) {
    return exchange(
        HttpRequest.newBuilder(uri("/transfers/" + transferId)).build(), "/transfers/{transferId}");
  }

  /** {@code Accept} göndermez; cevap Actuator'ın kendi medya tipiyle gelir. */
  Response health() {
    return exchange(HttpRequest.newBuilder(uri("/actuator/health")).build(), "/actuator/health");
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
