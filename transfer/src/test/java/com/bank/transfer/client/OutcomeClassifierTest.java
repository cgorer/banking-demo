package com.bank.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Unknown;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.client.ResourceAccessException;

/** İstisnaların ağdan bağımsız sınıflandırılması; ağ üzerinden hali {@link ParticipantClientIT}. */
class OutcomeClassifierTest {

  @ParameterizedTest
  @MethodSource
  void connectionThatWasNeverEstablishedIsNotProcessed(IOException cause) {
    assertThat(OutcomeClassifier.classify(new ResourceAccessException("I/O error", cause)))
        .isInstanceOf(NotProcessed.class);
  }

  static Stream<IOException> connectionThatWasNeverEstablishedIsNotProcessed() {
    return Stream.of(
        new ConnectException("refused"),
        new IOException("retrylimit=1 iken JDK böyle sarar", new ConnectException("refused")),
        new HttpConnectTimeoutException("connect timed out"));
  }

  @ParameterizedTest
  @MethodSource
  void everythingElseIsUnknown(RuntimeException failure) {
    assertThat(OutcomeClassifier.classify(failure)).isInstanceOf(Unknown.class);
  }

  static Stream<RuntimeException> everythingElseIsUnknown() {
    return Stream.of(
        new ResourceAccessException("I/O error", new HttpTimeoutException("request timed out")),
        new ResourceAccessException("I/O error", new SocketException("Connection reset")),
        new ResourceAccessException("I/O error", new IOException("closed")),
        new IllegalStateException("beklenmeyen"));
  }
}
