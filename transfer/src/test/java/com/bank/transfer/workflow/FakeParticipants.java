package com.bank.transfer.workflow;

import com.bank.account.v1.CaptureHoldRequest;
import com.bank.account.v1.CaptureHoldResponse;
import com.bank.account.v1.CaptureHoldResponse.Captured;
import com.bank.account.v1.HoldServiceGrpc;
import com.bank.account.v1.PlaceHoldRequest;
import com.bank.account.v1.PlaceHoldResponse;
import com.bank.account.v1.PlaceHoldResponse.Placed;
import com.bank.account.v1.ReleaseHoldRequest;
import com.bank.account.v1.ReleaseHoldResponse;
import com.bank.account.v1.ReleaseHoldResponse.Released;
import com.bank.fastgateway.v1.GetPaymentRequest;
import com.bank.fastgateway.v1.GetPaymentResponse;
import com.bank.fastgateway.v1.GetPaymentResponse.NotFound;
import com.bank.fastgateway.v1.PaymentAccepted;
import com.bank.fastgateway.v1.PaymentRejection;
import com.bank.fastgateway.v1.PaymentServiceGrpc;
import com.bank.fastgateway.v1.SendPaymentRequest;
import com.bank.fastgateway.v1.SendPaymentResponse;
import com.bank.fraud.v1.CheckTransferRequest;
import com.bank.fraud.v1.CheckTransferResponse;
import com.bank.fraud.v1.CheckTransferResponse.Approved;
import com.bank.fraud.v1.FraudServiceGrpc;
import com.bank.stock.v1.GetOrderRequest;
import com.bank.stock.v1.GetOrderResponse;
import com.bank.stock.v1.OrderExecuted;
import com.bank.stock.v1.OrderRejection;
import com.bank.stock.v1.OrderServiceGrpc;
import com.bank.stock.v1.PlaceOrderRequest;
import com.bank.stock.v1.PlaceOrderResponse;
import com.bank.transfer.client.FakeGrpcServer;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Dört katılımcının yerine geçen gerçek gRPC sunucuları. İstek ve cevabın biçimini {@code
 * contracts/*.proto}'dan üretilen kod korur (AC-38).
 */
final class FakeParticipants {

  static final String FRAUD_CHECK = "FraudService/CheckTransfer";
  static final String HOLD = "HoldService/PlaceHold";
  static final String PAYMENT = "PaymentService/SendPayment";
  static final String QUERY = "PaymentService/GetPayment";
  static final String CAPTURE = "HoldService/CaptureHold";
  static final String RELEASE = "HoldService/ReleaseHold";
  static final String ORDER = "OrderService/PlaceOrder";
  static final String ORDER_QUERY = "OrderService/GetOrder";

  static final GrpcAnswer<?> PAYMENT_ACCEPTED =
      replies(
          SendPaymentResponse.newBuilder()
              .setAccepted(PaymentAccepted.getDefaultInstance())
              .build());
  static final GrpcAnswer<?> STORED_ACCEPTANCE =
      replies(
          GetPaymentResponse.newBuilder()
              .setAccepted(PaymentAccepted.getDefaultInstance())
              .build());
  static final GrpcAnswer<?> PAYMENT_NOT_FOUND =
      replies(GetPaymentResponse.newBuilder().setNotFound(NotFound.getDefaultInstance()).build());

  static final GrpcAnswer<?> STORED_EXECUTION =
      replies(
          GetOrderResponse.newBuilder().setExecuted(OrderExecuted.getDefaultInstance()).build());

  private final FakeGrpcServer fraud = new FakeGrpcServer(new FakeFraud());
  private final FakeGrpcServer account = new FakeGrpcServer(new FakeHolds());
  private final FakeGrpcServer fast = new FakeGrpcServer(new FakePayments());
  private final FakeGrpcServer stock = new FakeGrpcServer(new FakeOrders());
  private final Map<String, GrpcAnswer<?>> answers = new ConcurrentHashMap<>();
  private final Map<String, Queue<GrpcAnswer<?>>> firstAnswers = new ConcurrentHashMap<>();
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private volatile Consumer<Call> observer = call -> {};

  /** Katılımcının bir çağrıya verdiği cevap. */
  interface GrpcAnswer<R> {
    void to(StreamObserver<R> call, FakeGrpcServer server, String errorDomain);
  }

  /**
   * @param operation {@code HoldService/PlaceHold} gibi
   */
  record Call(String operation, UUID transferId, String body) {}

  void register(DynamicPropertyRegistry registry) {
    registry.add("spring.grpc.client.channel.account.target", account::target);
    registry.add("spring.grpc.client.channel.fraud.target", fraud::target);
    registry.add("spring.grpc.client.channel.fast-gateway.target", fast::target);
    registry.add("spring.grpc.client.channel.stock.target", stock::target);
  }

  void shutdown() {
    fraud.close();
    account.close();
    fast.close();
    stock.close();
  }

  /** Her katılımcı her çağrıya olumlu cevap verir. */
  void reset() {
    calls.clear();
    answers.clear();
    observer = call -> {};
    firstAnswers.clear();
    answer(
        FRAUD_CHECK,
        replies(
            CheckTransferResponse.newBuilder().setApproved(Approved.getDefaultInstance()).build()));
    answer(
        HOLD,
        replies(PlaceHoldResponse.newBuilder().setPlaced(Placed.getDefaultInstance()).build()));
    answer(
        CAPTURE,
        replies(
            CaptureHoldResponse.newBuilder().setCaptured(Captured.getDefaultInstance()).build()));
    answer(
        RELEASE,
        replies(
            ReleaseHoldResponse.newBuilder().setReleased(Released.getDefaultInstance()).build()));
    answer(PAYMENT, PAYMENT_ACCEPTED);
    answer(QUERY, PAYMENT_NOT_FOUND);
    answer(
        ORDER,
        replies(
            PlaceOrderResponse.newBuilder()
                .setExecuted(OrderExecuted.getDefaultInstance())
                .build()));
    answer(
        ORDER_QUERY,
        replies(
            GetOrderResponse.newBuilder()
                .setNotFound(GetOrderResponse.NotFound.getDefaultInstance())
                .build()));
  }

  void answer(String operation, GrpcAnswer<?> answer) {
    answers.put(operation, answer);
  }

  /** Yalnızca bu havalenin çağrısına verilen cevap. */
  void answerFor(UUID transferId, String operation, GrpcAnswer<?> answer) {
    answers.put(operation + " " + transferId, answer);
  }

  /** İlk çağrılara sırayla bu cevaplar, sonrakilere önceden ayarlanmış cevap verilir. */
  void answerFirst(String operation, GrpcAnswer<?>... first) {
    firstAnswers.put(operation, new ConcurrentLinkedQueue<>(List.of(first)));
  }

  static <R> GrpcAnswer<R> replies(R answer) {
    return (call, server, errorDomain) -> {
      call.onNext(answer);
      call.onCompleted();
    };
  }

  static GrpcAnswer<?> rejects(CheckTransferResponse.Rejection rejection) {
    return replies(CheckTransferResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> rejects(PlaceHoldResponse.Rejection rejection) {
    return replies(PlaceHoldResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> rejects(PaymentRejection rejection) {
    return replies(SendPaymentResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> rejects(OrderRejection rejection) {
    return replies(PlaceOrderResponse.newBuilder().setRejection(rejection).build());
  }

  /** Karşı bankanın önceki gönderim için sakladığı ret. */
  static GrpcAnswer<?> storedRejection(PaymentRejection rejection) {
    return replies(GetPaymentResponse.newBuilder().setRejection(rejection).build());
  }

  /** Hisse servisinin önceki gönderim için sakladığı ret. */
  static GrpcAnswer<?> storedRejection(OrderRejection rejection) {
    return replies(GetOrderResponse.newBuilder().setRejection(rejection).build());
  }

  static GrpcAnswer<?> fails(Status.Code code, String reason) {
    return (call, server, errorDomain) ->
        call.onError(FakeGrpcServer.error(code, errorDomain, reason));
  }

  /** Katılımcı isteği işler, cevabı gönderemeden bağlantı kopar. */
  static GrpcAnswer<?> losesTheAnswer() {
    return (call, server, errorDomain) -> server.breakConnections(true);
  }

  /** Servisin değil kütüphanenin ya da aradaki bir proxy'nin ürettiği gibi, ayrıntısız hata. */
  static GrpcAnswer<?> failsWithoutDetail(Status.Code code) {
    return (call, server, errorDomain) -> call.onError(code.toStatus().asRuntimeException());
  }

  /** Çağrı katılımcıya ulaştığında, cevap dönmeden önce çalışır. */
  void onCall(Consumer<Call> observer) {
    this.observer = observer;
  }

  /** İsteğin içeriği, protobuf'ın metin biçiminde. */
  String requestOf(UUID transferId, String operation) {
    return calls.stream()
        .filter(call -> call.transferId().equals(transferId) && call.operation().equals(operation))
        .map(Call::body)
        .findFirst()
        .orElseThrow();
  }

  List<String> callsFor(UUID transferId) {
    return calls.stream()
        .filter(call -> call.transferId().equals(transferId))
        .map(Call::operation)
        .toList();
  }

  @SuppressWarnings("unchecked") // Cevabın türünü, ayarlandığı işlem belirler.
  private <R> void respond(
      String operation,
      String transferId,
      Object request,
      StreamObserver<R> response,
      FakeGrpcServer server,
      String errorDomain) {
    // Çağıran ölmüşse geç kalan cevap hata sayılmaz.
    ((ServerCallStreamObserver<R>) response).setOnCancelHandler(() -> {});
    var call = new Call(operation, UUID.fromString(transferId), request.toString());
    calls.add(call);
    var queued = firstAnswers.get(operation);
    var first = queued == null ? null : queued.poll();
    observer.accept(call);
    var usual = answers.getOrDefault(operation + " " + transferId, answers.get(operation));
    var answer = (GrpcAnswer<R>) (first == null ? usual : first);
    answer.to(response, server, errorDomain);
  }

  private final class FakeFraud extends FraudServiceGrpc.FraudServiceImplBase {
    @Override
    public void checkTransfer(
        CheckTransferRequest request, StreamObserver<CheckTransferResponse> response) {
      respond(FRAUD_CHECK, request.getTransferId(), request, response, fraud, "bank.fraud");
    }
  }

  private final class FakeHolds extends HoldServiceGrpc.HoldServiceImplBase {
    @Override
    public void placeHold(PlaceHoldRequest request, StreamObserver<PlaceHoldResponse> response) {
      respond(HOLD, request.getTransferId(), request, response, account, "bank.account");
    }

    @Override
    public void captureHold(
        CaptureHoldRequest request, StreamObserver<CaptureHoldResponse> response) {
      respond(CAPTURE, request.getTransferId(), request, response, account, "bank.account");
    }

    @Override
    public void releaseHold(
        ReleaseHoldRequest request, StreamObserver<ReleaseHoldResponse> response) {
      respond(RELEASE, request.getTransferId(), request, response, account, "bank.account");
    }
  }

  private final class FakePayments extends PaymentServiceGrpc.PaymentServiceImplBase {
    @Override
    public void sendPayment(
        SendPaymentRequest request, StreamObserver<SendPaymentResponse> response) {
      respond(PAYMENT, request.getTransferId(), request, response, fast, "bank.fastgateway");
    }

    @Override
    public void getPayment(GetPaymentRequest request, StreamObserver<GetPaymentResponse> response) {
      respond(QUERY, request.getTransferId(), request, response, fast, "bank.fastgateway");
    }
  }

  private final class FakeOrders extends OrderServiceGrpc.OrderServiceImplBase {

    @Override
    public void placeOrder(PlaceOrderRequest request, StreamObserver<PlaceOrderResponse> response) {
      respond(ORDER, request.getOrderId(), request, response, stock, "bank.stock");
    }

    @Override
    public void getOrder(GetOrderRequest request, StreamObserver<GetOrderResponse> response) {
      respond(ORDER_QUERY, request.getOrderId(), request, response, stock, "bank.stock");
    }
  }
}
