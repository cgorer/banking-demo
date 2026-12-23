package com.bank.notification.messaging;

/** Olay sözleşmeye uymuyor; yeniden denemek sonucu değiştirmez. Metni loga yazılır. */
class InvalidEventException extends RuntimeException {

  InvalidEventException(String message) {
    super(message);
  }
}
