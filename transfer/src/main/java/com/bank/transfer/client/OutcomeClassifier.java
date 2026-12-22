package com.bank.transfer.client;

import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.function.Predicate;

/**
 * SPEC 4.1 tablosu. Kesinlik yalnızca burada sayılan durumlarda vardır; tanınmayan her şey {@link
 * Unknown} olur.
 */
final class OutcomeClassifier {

  private static final int REQUEST_TIMEOUT = 408;
  private static final int SERVICE_UNAVAILABLE = 503;

  private OutcomeClassifier() {}

  static CallOutcome classify(HttpAnswer answer, Predicate<HttpAnswer> isExpectedSuccess) {
    var status = answer.status();
    if (answer.isSuccessful()) {
      return isExpectedSuccess.test(answer)
          ? new Success()
          : new Unknown("HTTP " + status + " cevabı okunamadı ya da beklenen sonucu taşımıyor");
    }
    if (status >= 400 && status < 500 && status != REQUEST_TIMEOUT) {
      var code = answer.problemCode();
      return new Rejected(status, code.isBlank() ? "HTTP_" + status : code);
    }
    if (status == SERVICE_UNAVAILABLE && answer.problemCode().equals("TEMPORARILY_UNAVAILABLE")) {
      return new NotProcessed("TEMPORARILY_UNAVAILABLE");
    }
    return new Unknown("HTTP " + status);
  }

  /**
   * İstemci asıl nedeni sarabildiği için bütün zincire bakılır. {@link ConnectException} yalnızca
   * istek hiç gönderilmediyse "işlenmedi" demektir; bunu JDK'nın gizli tekrarının kapalı olması
   * sağlar ({@link ParticipantConfig}).
   */
  static CallOutcome classify(Throwable failure) {
    for (var cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof HttpConnectTimeoutException) {
        return new NotProcessed("Bağlantı zaman aşımına uğradı");
      }
      if (cause instanceof ConnectException) {
        return new NotProcessed("Bağlantı kurulamadı");
      }
    }
    return new Unknown(failure.toString());
  }
}
