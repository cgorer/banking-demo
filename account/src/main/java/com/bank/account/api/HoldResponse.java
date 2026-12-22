package com.bank.account.api;

import com.bank.account.domain.HoldState;
import java.util.UUID;

record HoldResponse(UUID transferId, HoldState state) {}
