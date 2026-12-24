package com.bank.transfer.client;

import com.bank.stock.v1.GetOrderRequest;
import com.bank.stock.v1.GetOrderResponse;
import com.bank.stock.v1.OrderServiceGrpc;
import com.bank.stock.v1.PlaceOrderRequest;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.domain.StockPurchase;
import java.util.UUID;

public class StockClient {

  private final ParticipantGrpc grpc;

  StockClient(ParticipantGrpc grpc) {
    this.grpc = grpc;
  }

  public CallOutcome place(UUID orderId, StockPurchase purchase) {
    var request =
        PlaceOrderRequest.newBuilder()
            .setOrderId(orderId.toString())
            .setSenderIban(purchase.senderIban().value())
            .setSymbol(purchase.symbol().value())
            .setQuantity(purchase.quantity())
            .setPrice(purchase.price().toString())
            .build();
    return grpc.call(
        orderId,
        OrderServiceGrpc.getPlaceOrderMethod(),
        request,
        answer ->
            switch (answer.getResultCase()) {
              case EXECUTED -> new Success();
              case REJECTION -> GrpcOutcomeClassifier.classifyRejection(answer.getRejection());
              case RESULT_NOT_SET -> GrpcOutcomeClassifier.noResult();
            });
  }

  /** Sonucu belirsiz bir emirden sonra hisse servisinin kararını sorar. */
  public DecisionLookup query(UUID orderId) {
    return grpc.call(
        orderId,
        OrderServiceGrpc.getGetOrderMethod(),
        GetOrderRequest.newBuilder().setOrderId(orderId.toString()).build(),
        StockClient::lookup,
        // Hata, ayrıntılı bile olsa, saklanmış bir karar değildir.
        failure -> new DecisionLookup.NoAnswer(failure.toString()));
  }

  private static DecisionLookup lookup(GetOrderResponse answer) {
    return switch (answer.getResultCase()) {
      case EXECUTED -> new DecisionLookup.Accepted();
      case REJECTION ->
          GrpcOutcomeClassifier.classifyRejection(answer.getRejection())
                  instanceof Rejected(var status, var code)
              ? new DecisionLookup.Rejected(code)
              : new DecisionLookup.NoAnswer("Tanınmayan ret: " + answer.getRejection());
      case NOT_FOUND -> new DecisionLookup.NotFound();
      case RESULT_NOT_SET -> new DecisionLookup.NoAnswer("Cevap sonuç taşımıyor");
    };
  }
}
