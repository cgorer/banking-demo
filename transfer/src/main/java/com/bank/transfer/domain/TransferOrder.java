package com.bank.transfer.domain;

/** Müşterinin istediği havale. İki istek, bu üç alan eşitse aynı içeriktedir. */
public record TransferOrder(Iban senderIban, Iban receiverIban, Amount amount) {

  public TransferOrder {
    if (senderIban == null || receiverIban == null || amount == null) {
      throw new IllegalArgumentException("senderIban, receiverIban ve amount zorunludur");
    }
    if (senderIban.equals(receiverIban)) {
      throw new IllegalArgumentException("Gönderen ve alıcı farklı olmalı");
    }
  }
}
