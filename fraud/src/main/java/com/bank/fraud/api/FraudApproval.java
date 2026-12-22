package com.bank.fraud.api;

import com.bank.fraud.domain.FraudDecision;
import java.util.UUID;

record FraudApproval(UUID transferId, FraudDecision decision) {}
