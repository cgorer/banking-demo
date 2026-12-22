package com.bank.notification.api;

import java.util.UUID;

record NotificationResponse(UUID transferId, Status status) {

  enum Status {
    SENT
  }
}
