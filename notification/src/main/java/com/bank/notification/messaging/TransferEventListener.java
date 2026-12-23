package com.bank.notification.messaging;

import com.bank.notification.domain.Notification;
import com.bank.notification.service.NotificationService;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Okuma konumu metot döndükten, yani bildirim yazıldıktan sonra ilerler. Arada kapanan uygulama
 * olayı yeniden okur; tekrarı {@link NotificationService} eler. Hataları {@link
 * TransferEventErrorConfiguration} yönetir.
 */
@Component
class TransferEventListener {

  private static final Logger log = LoggerFactory.getLogger(TransferEventListener.class);

  private final NotificationService service;
  private final JsonMapper json;

  TransferEventListener(NotificationService service, JsonMapper json) {
    this.service = service;
    this.json = json;
  }

  @KafkaListener(topics = "transfer.events")
  void on(ConsumerRecord<String, String> event) {
    var type = typeOf(event);
    if (!type.equals("TransferFinished")) {
      log.warn("Tanınmayan olay atlandı transferId={} eventType={}", event.key(), type);
      return;
    }
    service.send(read(event.value()));
  }

  private static String typeOf(ConsumerRecord<String, String> event) {
    var header = event.headers().lastHeader("eventType");
    if (header == null || header.value() == null) {
      throw new InvalidEventException("eventType header'ı yok");
    }
    return new String(header.value(), StandardCharsets.UTF_8);
  }

  private Notification read(String value) {
    if (value == null) {
      throw new InvalidEventException("Mesaj boş");
    }
    try {
      var event = json.readValue(value, TransferFinished.class);
      if (event == null) {
        throw new InvalidEventException("Mesaj boş");
      }
      return event.toNotification();
    } catch (JacksonException e) {
      // Jackson'ın metni mesajdaki değeri de içerir; loga yalnızca alanın adı yazılır.
      throw new InvalidEventException("Mesaj okunamadı " + e.getPathReference());
    } catch (IllegalArgumentException e) {
      throw new InvalidEventException(e.getMessage());
    }
  }
}
