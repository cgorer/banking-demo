package com.bank.transfer.client;

import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.ErrorInfo;
import io.grpc.Status;
import io.grpc.protobuf.StatusProto;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.Map;

/**
 * SPEC 19.3.3 tablosu. Kesinlik yalnızca burada sayılan durumlarda vardır; tanınmayan her şey
 * {@link Unknown} olur.
 *
 * <p>{@code UNAVAILABLE} tek başına hiçbir şey kanıtlamaz: gRPC onu bağlantı kurulamadığında da,
 * istek işlendikten sonra bağlantı koptuğunda da üretir.
 */
final class GrpcOutcomeClassifier {

  // Retler Temporal geçmişinde REST'teki durum koduyla durur (SPEC 19.3.6).
  private static final int BUSINESS_REJECTION = 422;

  private static final Map<Status.Code, Integer> REFUSALS =
      Map.of(
          Status.Code.INVALID_ARGUMENT, 400,
          Status.Code.NOT_FOUND, 404,
          Status.Code.FAILED_PRECONDITION, 409);

  private GrpcOutcomeClassifier() {}

  /** Cevaptaki ret kodu; istemcinin tanımadığı kod ret sayılmaz. */
  static CallOutcome classifyRejection(Enum<?> rejection) {
    var code = rejection.name();
    return code.equals("UNRECOGNIZED") || code.endsWith("_UNSPECIFIED")
        ? new Unknown("Tanınmayan ret: " + code)
        : new Rejected(BUSINESS_REJECTION, code);
  }

  /** Başarılı ama sonuç taşımayan cevap. */
  static CallOutcome noResult() {
    return new Unknown("Cevap sonuç taşımıyor");
  }

  /**
   * @param domain katılımcının {@code ErrorInfo} alanı; başkasının ürettiği ayrıntı dikkate alınmaz
   */
  static CallOutcome classify(RuntimeException failure, String domain) {
    var code = Status.fromThrowable(failure).getCode();
    var reason = reasonOf(failure, domain);
    if (code == Status.Code.UNAVAILABLE) {
      if (reason.equals("TEMPORARILY_UNAVAILABLE")) {
        return new NotProcessed(reason);
      }
      if (wasNeverConnected(failure)) {
        return new NotProcessed("Bağlantı kurulamadı");
      }
    }
    var refusal = REFUSALS.get(code);
    return refusal == null || reason.isEmpty()
        ? new Unknown(failure.toString())
        : new Rejected(refusal, reason);
  }

  /**
   * Bu istisnalar yalnızca bağlantı kurulurken oluşur, istek gönderildikten sonra oluşamaz.
   * grpc-java bunu belgelemez; {@code ParticipantGrpcIT} gerçek ağda sınar.
   */
  private static boolean wasNeverConnected(Throwable failure) {
    for (var cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
        return true;
      }
    }
    return false;
  }

  /** Katılımcının bilerek döndüğü hatanın kodu; öyle bir ayrıntı yoksa boş metin. */
  private static String reasonOf(RuntimeException failure, String domain) {
    var status = StatusProto.fromThrowable(failure);
    if (status == null) {
      return "";
    }
    return status.getDetailsList().stream()
        .filter(detail -> detail.is(ErrorInfo.class))
        .map(GrpcOutcomeClassifier::errorInfo)
        .filter(info -> info.getDomain().equals(domain))
        .map(ErrorInfo::getReason)
        .findFirst()
        .orElse("");
  }

  private static ErrorInfo errorInfo(Any detail) {
    try {
      return detail.unpack(ErrorInfo.class);
    } catch (InvalidProtocolBufferException e) {
      return ErrorInfo.getDefaultInstance();
    }
  }
}
