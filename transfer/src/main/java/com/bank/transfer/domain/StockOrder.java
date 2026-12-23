package com.bank.transfer.domain;

import java.util.UUID;

/** Hisse emrinin güncel hali. {@code failureCode} yalnızca emir başarısızsa doludur. */
public record StockOrder(
    UUID id,
    StockPurchase purchase,
    TransferStatus status,
    FailureCode failureCode,
    boolean attentionRequired) {}
