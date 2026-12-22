package com.bank.fraud;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class FraudCheckClient {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("fraud");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  FraudCheckClient(int port) {
    this.port = port;
  }

  Response check(UUID transferId, String receiverIban, String amount) {
    return send(
        transferId.toString(),
        "{\"receiverIban\":\"%s\",\"amount\":\"%s\"}".formatted(receiverIban, amount));
  }

  Response send(String transferId, String body) {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:%d/fraud-checks/%s".formatted(port, transferId)))
            .header("Content-Type", "application/json")
            .PUT(BodyPublishers.ofString(body))
            .build();
    try {
      var response = HTTP.send(request, BodyHandlers.ofString());
      var mediaType = response.headers().firstValue("Content-Type").orElse("").split(";")[0];
      CONTRACT.assertResponse(
          "PUT", "/fraud-checks/{transferId}", response.statusCode(), mediaType, response.body());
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
