package com.bank.stock.domain;

/** Emir ve değişmeyen kararı. */
public record DecidedOrder(Order order, OrderDecision decision) {}
