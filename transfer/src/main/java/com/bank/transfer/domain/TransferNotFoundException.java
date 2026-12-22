package com.bank.transfer.domain;

import java.util.UUID;

public class TransferNotFoundException extends RuntimeException {

  public TransferNotFoundException(UUID transferId) {
    super("Havale yok: " + transferId);
  }
}
