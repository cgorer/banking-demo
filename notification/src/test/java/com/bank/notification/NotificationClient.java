package com.bank.notification;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class NotificationClient {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("notification");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  NotificationClient(int port) {
    this.port = port;
  }

  static String body(String receiverIban, String amount, String outcome, String failureCode) {
    return """
    {"senderIban":"TR060006200000000000001001","receiverIban":"%s","amount":"%s",\
    "outcome":"%s","failureCode":%s}\
    """
        .formatted(
            receiverIban, amount, outcome, failureCode == null ? "null" : '"' + failureCode + '"');
  }

  Response send(String transferId, String body) {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:%d/notifications/%s".formatted(port, transferId)))
            .header("Content-Type", "application/json")
            .PUT(BodyPublishers.ofString(body))
            .build();
    return exchange(request, "/notifications/{transferId}");
  }

  /** {@code Accept} göndermez; cevap Actuator'ın kendi medya tipiyle gelir. */
  Response health() {
    var uri = URI.create("http://localhost:%d/actuator/health".formatted(port));
    return exchange(HttpRequest.newBuilder(uri).build(), "/actuator/health");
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
