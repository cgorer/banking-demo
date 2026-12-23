package com.bank.transfer.api;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.StockOrder;
import com.bank.transfer.domain.TransferStatus;
import java.util.UUID;

record StockOrderResponse(
    UUID orderId,
    String senderIban,
    String symbol,
    long quantity,
    String price,
    String amount,
    TransferStatus status,
    FailureCode failureCode,
    boolean attentionRequired) {

  static StockOrderResponse from(StockOrder order) {
    var purchase = order.purchase();
    return new StockOrderResponse(
        order.id(),
        purchase.senderIban().value(),
        purchase.symbol().value(),
        purchase.quantity(),
        purchase.price().toString(),
        purchase.amount().toString(),
        order.status(),
        order.failureCode(),
        order.attentionRequired());
  }
}
