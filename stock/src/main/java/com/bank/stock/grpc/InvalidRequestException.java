package com.bank.stock.grpc;

/** İstek sözleşmeye uymuyor; iş başlamadan fırlatılır. */
class InvalidRequestException extends RuntimeException {

  InvalidRequestException(IllegalArgumentException cause) {
    super(cause);
  }
}
