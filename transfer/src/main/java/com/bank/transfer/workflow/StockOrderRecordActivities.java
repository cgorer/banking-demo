package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;

/**
 * Hisse emrinin durumu. Ön ek, aynı worker'daki havale activity'leriyle adların çakışmasını önler.
 */
@ActivityInterface(namePrefix = "StockOrder")
public interface StockOrderRecordActivities extends OutcomeActivities {}
