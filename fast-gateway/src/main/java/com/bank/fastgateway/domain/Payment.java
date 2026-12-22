package com.bank.fastgateway.domain;

/** Karşı bankanın değişmeyen kararı. */
public record Payment(PaymentOrder order, PaymentDecision decision) {}
