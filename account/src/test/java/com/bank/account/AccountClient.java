package com.bank.account;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Servisi HTTP üzerinden çağırır ve her cevabı sözleşmeyle doğrular (AC-38). */
class AccountClient {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("account");
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private final int port;

  AccountClient(int port) {
    this.port = port;
  }

  Response placeHold(UUID transferId, String iban, String amount) {
    return sendHold(
        transferId.toString(), "{\"iban\":\"%s\",\"amount\":\"%s\"}".formatted(iban, amount));
  }

  Response sendHold(String transferId, String body) {
    var request =
        HttpRequest.newBuilder(uri("/holds/" + transferId))
            .header("Content-Type", "application/json")
            .PUT(BodyPublishers.ofString(body))
            .build();
    return exchange(request, "/holds/{transferId}");
  }

  Response capture(UUID transferId) {
    return settle(transferId.toString(), "capture");
  }

  Response release(UUID transferId) {
    return settle(transferId.toString(), "release");
  }

  /**
   * @param action {@code capture} ya da {@code release}
   */
  Response settle(String transferId, String action) {
    var request =
        HttpRequest.newBuilder(uri("/holds/%s/%s".formatted(transferId, action)))
            .POST(BodyPublishers.noBody())
            .build();
    return exchange(request, "/holds/{transferId}/" + action);
  }

  Response getAccount(String iban) {
    return exchange(HttpRequest.newBuilder(uri("/accounts/" + iban)).build(), "/accounts/{iban}");
  }

  /** {@code Accept} göndermez; cevap Actuator'ın kendi medya tipiyle gelir. */
  Response health() {
    return exchange(HttpRequest.newBuilder(uri("/actuator/health")).build(), "/actuator/health");
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + port + path);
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
