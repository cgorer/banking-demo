package com.bank.notification.service;

import com.bank.notification.domain.IdempotencyConflictException;
import com.bank.notification.domain.Notification;
import com.bank.notification.domain.StockOrderNotification;
import com.bank.notification.persistence.NotificationRepository;
import com.bank.notification.persistence.StockOrderNotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {

  private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

  private final NotificationRepository repository;
  private final StockOrderNotificationRepository stockOrders;

  NotificationService(
      NotificationRepository repository, StockOrderNotificationRepository stockOrders) {
    this.repository = repository;
    this.stockOrders = stockOrders;
  }

  /** V1'de gönderim, bildirimi kaydetmek ve loglamaktır. Tekrar gelen çağrı yeniden göndermez. */
  public void send(Notification notification) {
    var transferId = notification.transferId();
    if (repository.saveIfAbsent(notification)) {
      log.info(
          "Bildirim gönderildi transferId={} sender={} receiver={} outcome={}",
          transferId,
          notification.senderIban().masked(),
          notification.receiverIban().masked(),
          notification.result().outcome());
      return;
    }
    // Tutarlar her iki tarafta da iki ondalıklıdır, record eşitliği yeterlidir.
    if (!repository.get(transferId).equals(notification)) {
      throw new IdempotencyConflictException(transferId);
    }
  }

  /** Hisse emrinin sonucu; kurallar havaleninkiyle aynıdır. */
  public void send(StockOrderNotification notification) {
    var orderId = notification.orderId();
    if (stockOrders.saveIfAbsent(notification)) {
      log.info(
          "Bildirim gönderildi orderId={} sender={} symbol={} outcome={}",
          orderId,
          notification.senderIban().masked(),
          notification.symbol().value(),
          notification.outcome());
      return;
    }
    if (!stockOrders.get(orderId).equals(notification)) {
      throw new IdempotencyConflictException(orderId);
    }
  }
}
