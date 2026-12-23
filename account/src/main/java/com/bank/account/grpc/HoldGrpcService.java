package com.bank.account.grpc;

import com.bank.account.domain.Amount;
import com.bank.account.domain.HoldRejection;
import com.bank.account.domain.Iban;
import com.bank.account.domain.StrictUuid;
import com.bank.account.service.HoldService;
import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.CaptureHoldResponse;
import com.bank.account.v1.CaptureHoldResponse.Captured;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.PlaceHoldResponse;
import com.bank.account.v1.PlaceHoldResponse.Placed;
import com.bank.account.v1.PlaceHoldResponse.Rejection;
import com.bank.account.v1.ReleaseHoldRequest;
import com.bank.account.v1.ReleaseHoldResponse;
import com.bank.account.v1.ReleaseHoldResponse.Released;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;
import org.springframework.grpc.server.service.GrpcService;

/**
 * SPEC 5.3 tablosu. Ret bir hata değil, cevaptır (SPEC 19.3.2). Fırlatılan istisnaları {@link
 * GrpcErrorAdvice} çevirir.
 */
@GrpcService
class HoldGrpcService extends HoldServiceGrpc.HoldServiceImplBase {

  private final HoldService service;

  HoldGrpcService(HoldService service) {
    this.service = service;
  }

  @Override
  public void placeHold(PlaceHoldRequest request, StreamObserver<PlaceHoldResponse> response) {
    var transferId = parse(() -> StrictUuid.parse(request.getTransferId()));
    var iban = parse(() -> new Iban(request.getIban()));
    var amount = parse(() -> Amount.parse(request.getAmount()));

    var hold = service.place(transferId, iban, amount);
    switch (hold.state()) {
      case HELD, CAPTURED ->
          answer(
              response,
              PlaceHoldResponse.newBuilder().setPlaced(Placed.getDefaultInstance()).build());
      case REJECTED ->
          answer(
              response,
              PlaceHoldResponse.newBuilder().setRejection(rejection(hold.rejection())).build());
      case RELEASED -> refuse(response, "Bloke konamadı", "HOLD_ALREADY_RELEASED");
    }
  }

  @Override
  public void captureHold(
      CaptureHoldRequest request, StreamObserver<CaptureHoldResponse> response) {
    var hold = service.capture(parse(() -> StrictUuid.parse(request.getTransferId())));
    if (hold.isEmpty()) {
      response.onError(
          GrpcErrors.error(Status.Code.NOT_FOUND, "Bloke bulunamadı", "HOLD_NOT_FOUND"));
      return;
    }
    switch (hold.get().state()) {
      case CAPTURED ->
          answer(
              response,
              CaptureHoldResponse.newBuilder().setCaptured(Captured.getDefaultInstance()).build());
      case RELEASED -> refuse(response, "Bloke kesinleştirilemez", "HOLD_ALREADY_RELEASED");
      case REJECTED -> refuse(response, "Bloke kesinleştirilemez", "HOLD_REJECTED");
      case HELD -> throw new IllegalStateException("Capture sonrası bloke HELD kaldı");
    }
  }

  @Override
  public void releaseHold(
      ReleaseHoldRequest request, StreamObserver<ReleaseHoldResponse> response) {
    var hold = service.release(parse(() -> StrictUuid.parse(request.getTransferId())));
    switch (hold.state()) {
      case RELEASED, REJECTED ->
          answer(
              response,
              ReleaseHoldResponse.newBuilder().setReleased(Released.getDefaultInstance()).build());
      case CAPTURED -> refuse(response, "Bloke serbest bırakılamaz", "HOLD_ALREADY_CAPTURED");
      case HELD -> throw new IllegalStateException("Release sonrası bloke HELD kaldı");
    }
  }

  private static Rejection rejection(HoldRejection rejection) {
    return switch (rejection) {
      case INSUFFICIENT_FUNDS -> Rejection.INSUFFICIENT_FUNDS;
      case ACCOUNT_NOT_FOUND -> Rejection.ACCOUNT_NOT_FOUND;
    };
  }

  private static <R> void answer(StreamObserver<R> response, R answer) {
    response.onNext(answer);
    response.onCompleted();
  }

  /** Blokenin durumu bu işleme izin vermiyor. */
  private static void refuse(StreamObserver<?> response, String message, String reason) {
    response.onError(GrpcErrors.error(Status.Code.FAILED_PRECONDITION, message, reason));
  }

  /** Yalnızca buradaki hata "geçersiz istek"tir; iş sırasında oluşan aynı tipte hata değildir. */
  private static <T> T parse(Supplier<T> field) {
    try {
      return field.get();
    } catch (IllegalArgumentException e) {
      throw new InvalidRequestException(e);
    }
  }
}
