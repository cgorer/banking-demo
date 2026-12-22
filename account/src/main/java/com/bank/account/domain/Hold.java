package com.bank.account.domain;

import java.util.UUID;

/**
 * Bir havalenin bloke kaydı.
 *
 * @param iban bloke gelmeden release edilen kayıtta {@code null}
 * @param amount bloke gelmeden release edilen kayıtta {@code null}
 * @param rejection yalnızca {@code REJECTED} kayıtta doludur
 */
public record Hold(
    UUID transferId, Iban iban, Amount amount, HoldState state, HoldRejection rejection) {

  public boolean isFor(Iban iban, Amount amount) {
    return iban.equals(this.iban) && amount.value().compareTo(this.amount.value()) == 0;
  }
}
