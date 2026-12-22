package com.bank.transfer.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.UUID;

/** FAST dışındaki katılımcı çağrıları. */
@ActivityInterface
public interface ParticipantActivities {

  StepResult checkFraud(UUID transferId);

  StepResult placeHold(UUID transferId);

  StepResult captureHold(UUID transferId);

  StepResult notifyCustomer(UUID transferId);
}
