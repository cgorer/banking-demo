package com.bank.notification.api;

import com.bank.notification.service.NotificationService;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class NotificationController {

  private final NotificationService service;

  NotificationController(NotificationService service) {
    this.service = service;
  }

  @PutMapping("/notifications/{transferId}")
  NotificationResponse send(
      @PathVariable UUID transferId, @RequestBody NotificationRequest request) {
    service.send(request.toNotification(transferId));
    return new NotificationResponse(transferId, NotificationResponse.Status.SENT);
  }
}
