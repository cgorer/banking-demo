package com.bank.transfer.domain;

/** Denemenin kayıttaki sonucu (SPEC 4.1). */
public enum AttemptOutcome {
  STARTED,
  SUCCESS,
  REJECTED,
  NOT_PROCESSED,
  UNKNOWN
}
