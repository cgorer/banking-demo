package com.bank.notification.domain;

/** Hisse emri sözleşmesindeki kodlar ve müşteriye gösterilen nedenleri. */
public enum StockOrderFailureCode {
  INSUFFICIENT_FUNDS("bakiyeniz yetersiz"),
  ACCOUNT_NOT_FOUND("hesap bulunamadı"),
  ACCOUNT_UNAVAILABLE("geçici bir teknik sorun oluştu"),
  STOCK_REJECTED("emir kabul edilmedi"),
  STOCK_UNAVAILABLE("hisse servisine ulaşılamadı"),
  INTERNAL_ERROR("geçici bir teknik sorun oluştu");

  private final String customerReason;

  StockOrderFailureCode(String customerReason) {
    this.customerReason = customerReason;
  }

  String customerReason() {
    return customerReason;
  }
}
