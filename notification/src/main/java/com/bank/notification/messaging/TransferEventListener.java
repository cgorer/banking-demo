package com.bank.notification.messaging;

import com.bank.notification.service.NotificationService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Okuma konumu metot döndükten, yani bildirim yazıldıktan sonra ilerler. Arada kapanan uygulama
 * olayı yeniden okur; tekrarı {@link NotificationService} eler.
 */
@Component
class TransferEventListener {

  private final NotificationService service;
  private final JsonMapper json;

  TransferEventListener(NotificationService service, JsonMapper json) {
    this.service = service;
    this.json = json;
  }

  @KafkaListener(topics = "transfer.events")
  void on(String event) {
    service.send(json.readValue(event, TransferFinished.class).toNotification());
  }
}
