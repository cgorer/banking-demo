package com.bank.transfer.client;

import com.bank.transfer.client.ParticipantProperties.Endpoint;
import java.net.http.HttpClient;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Tek bir katılımcıya istek gönderir. Hata fırlatmaz; her sonuç bir değere çevrilir. */
class ParticipantHttp {

  private final RestClient rest;

  ParticipantHttp(HttpClient http, Endpoint endpoint) {
    var requests = new JdkClientHttpRequestFactory(http);
    requests.setReadTimeout(endpoint.responseTimeout());
    this.rest = RestClient.builder().baseUrl(endpoint.baseUrl()).requestFactory(requests).build();
  }

  CallOutcome put(
      String path, UUID transferId, Object body, Predicate<HttpAnswer> isExpectedSuccess) {
    var request =
        rest.put().uri(path, transferId).contentType(MediaType.APPLICATION_JSON).body(body);
    return call(request, transferId, isExpectedSuccess);
  }

  CallOutcome post(String path, UUID transferId, Predicate<HttpAnswer> isExpectedSuccess) {
    return call(rest.post().uri(path, transferId), transferId, isExpectedSuccess);
  }

  <T> T get(
      String path,
      UUID transferId,
      Function<HttpAnswer, T> onAnswer,
      Function<RuntimeException, T> onFailure) {
    return exchange(rest.method(HttpMethod.GET).uri(path, transferId), onAnswer, onFailure);
  }

  private static CallOutcome call(
      RestClient.RequestHeadersSpec<?> request,
      UUID transferId,
      Predicate<HttpAnswer> isExpectedSuccess) {
    Predicate<HttpAnswer> isForThisTransfer =
        answer -> answer.text("transferId").equals(transferId.toString());
    return exchange(
        request,
        answer -> OutcomeClassifier.classify(answer, isForThisTransfer.and(isExpectedSuccess)),
        OutcomeClassifier::classify);
  }

  /** Gövde de burada okunur: yarıda kesilen cevap, hiç gelmemiş cevap gibi ele alınır. */
  private static <T> T exchange(
      RestClient.RequestHeadersSpec<?> request,
      Function<HttpAnswer, T> onAnswer,
      Function<RuntimeException, T> onFailure) {
    HttpAnswer answer;
    try {
      answer =
          request
              .accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON)
              .exchange((sent, response) ->
                  new HttpAnswer(
                      response.getStatusCode().value(),
                      response.getHeaders().getContentType(),
                      response.getBody().readAllBytes()));
    } catch (RuntimeException e) {
      return onFailure.apply(e);
    }
    return onAnswer.apply(answer);
  }
}
