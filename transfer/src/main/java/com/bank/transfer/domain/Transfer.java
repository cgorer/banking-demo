package com.bank.transfer.domain;

import java.util.UUID;

/** Havalenin güncel hali. {@code failureCode} yalnızca havale başarısızsa doludur. */
public record Transfer(
    UUID id,
    TransferOrder order,
    TransferStatus status,
    FailureCode failureCode,
    NotificationStatus notificationStatus,
    boolean attentionRequired) {}
