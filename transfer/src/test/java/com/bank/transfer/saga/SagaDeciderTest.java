package com.bank.transfer.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.transfer.client.CallOutcome;
import com.bank.transfer.client.CallOutcome.NotProcessed;
import com.bank.transfer.client.CallOutcome.Rejected;
import com.bank.transfer.client.CallOutcome.Success;
import com.bank.transfer.client.CallOutcome.Unknown;
import com.bank.transfer.domain.SagaStep;
import com.bank.transfer.saga.SagaDecision.Complete;
import com.bank.transfer.saga.SagaDecision.Finish;
import com.bank.transfer.saga.SagaDecision.ManualReview;
import com.bank.transfer.saga.SagaDecision.MoveTo;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;

class SagaDeciderTest {

  @Test
  void successMovesToTheNextStep() {
    assertThat(afterSuccess(SagaStep.FRAUD_CHECK)).isEqualTo(new MoveTo(SagaStep.HOLD));
    assertThat(afterSuccess(SagaStep.HOLD)).isEqualTo(new MoveTo(SagaStep.FAST_SEND));
    assertThat(afterSuccess(SagaStep.FAST_SEND)).isEqualTo(new MoveTo(SagaStep.CAPTURE));
    assertThat(afterSuccess(SagaStep.CAPTURE)).isEqualTo(new Complete());
    assertThat(afterSuccess(SagaStep.NOTIFY)).isEqualTo(new Finish());
  }

  @ParameterizedTest
  @EnumSource(
      value = SagaStep.class,
      mode = Mode.EXCLUDE,
      names = {"DONE", "MANUAL_REVIEW"})
  void anythingButSuccessStopsTheSaga(SagaStep step) {
    var outcomes = List.of(new Rejected("CODE"), new NotProcessed("neden"), new Unknown("neden"));

    for (CallOutcome outcome : outcomes) {
      assertThat(SagaDecider.decide(step, outcome)).isInstanceOf(ManualReview.class);
    }
  }

  private static SagaDecision afterSuccess(SagaStep step) {
    return SagaDecider.decide(step, new Success());
  }
}
