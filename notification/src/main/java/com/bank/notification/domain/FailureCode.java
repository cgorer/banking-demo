package com.bank.notification.domain;

/** Sözleşmedeki kodlar ve müşteriye gösterilen nedenleri. */
public enum FailureCode {
  FRAUD_LIMIT_EXCEEDED("tutar, izin verilen havale limitini aşıyor"),
  // Müşteriye kara liste bilgisi verilmez.
  FRAUD_BLACKLISTED("güvenlik kontrolünden geçemedi"),
  FRAUD_UNAVAILABLE("geçici bir teknik sorun oluştu"),
  INSUFFICIENT_FUNDS("bakiyeniz yetersiz"),
  ACCOUNT_NOT_FOUND("gönderen hesap bulunamadı"),
  ACCOUNT_UNAVAILABLE("geçici bir teknik sorun oluştu"),
  RECEIVER_ACCOUNT_CLOSED("alıcı hesap kapalı"),
  FAST_REJECTED("alıcı banka işlemi reddetti"),
  FAST_UNAVAILABLE("alıcı bankaya ulaşılamadı"),
  INTERNAL_ERROR("geçici bir teknik sorun oluştu");

  private final String customerReason;

  FailureCode(String customerReason) {
    this.customerReason = customerReason;
  }

  String customerReason() {
    return customerReason;
  }
}
