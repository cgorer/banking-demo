package com.bank.transfer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.temporal.api.common.v1.ActivityType;
import io.temporal.api.history.v1.HistoryEvent;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.workflow.Workflow;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Kayıtlı havale geçmişlerini güncel workflow koduyla yeniden oynatır (AC-43). Düşerse değişiklik
 * yayınlandığında süren havaleler durur; ne yapılacağı {@code histories/README.md} içindedir.
 */
class WorkflowReplayTest {

  private static final Path HISTORIES = Path.of("src/test/resources/histories");

  /**
   * Dosya adının söylediği yolun gerçekten kaydedildiğini, geçilen adımlar gösterir. Hepsi fraud ve
   * bloke ile başlar; {@code v2}'den itibaren bildirim adımı yoktur.
   */
  @ParameterizedTest
  @CsvSource({
    "v1-completed, SendPayment CaptureHold Complete NotifyCustomer MarkNotified",
    "v1-rejected, SendPayment ReleaseHold Reject NotifyCustomer MarkNotified",
    "v1-payment-retried, SendPayment SendPayment CaptureHold Complete NotifyCustomer MarkNotified",
    "v1-uncertain-accepted, SendPayment ResolvePayment CaptureHold Complete NotifyCustomer MarkNotified",
    "v1-uncertain-rejected, SendPayment ResolvePayment ReleaseHold Reject NotifyCustomer MarkNotified",
    "v2-completed, SendPayment CaptureHold Complete",
    "v2-rejected, SendPayment ReleaseHold Reject",
    "v2-payment-retried, SendPayment SendPayment CaptureHold Complete",
    "v2-uncertain-accepted, SendPayment ResolvePayment CaptureHold Complete",
    "v2-uncertain-rejected, SendPayment ResolvePayment ReleaseHold Reject",
  })
  void ac43_everyKindOfTransferIsRecorded(String name, String steps) throws IOException {
    var history = Files.readString(HISTORIES.resolve(name + ".json"));

    var events = WorkflowExecutionHistory.fromJson(history).getEvents();

    assertThat(
            events.stream()
                .filter(HistoryEvent::hasActivityTaskScheduledEventAttributes)
                .map(event -> event.getActivityTaskScheduledEventAttributes().getActivityType())
                .map(ActivityType::getName))
        .containsExactly(("CheckFraud PlaceHold " + steps).split(" "));
  }

  @ParameterizedTest
  @MethodSource("histories")
  void ac43_ac68_recordedTransferCanBeReplayed(Path history) {
    assertThatCode(() -> replay(history, TransferWorkflowImpl.class)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @MethodSource("histories")
  void ac43_addedStepIsNoticed(Path history) {
    assertThatThrownBy(() -> replay(history, WithAddedStep.class))
        .hasStackTraceContaining("NonDeterministicException");
  }

  @ParameterizedTest
  @MethodSource("histories")
  void stepAddedWithGetVersionIsCompatible(Path history) {
    assertThatCode(() -> replay(history, WithVersionedStep.class)).doesNotThrowAnyException();
  }

  static List<Path> histories() throws IOException {
    try (var files = Files.list(HISTORIES)) {
      return files.filter(file -> file.toString().endsWith(".json")).sorted().toList();
    }
  }

  private static void replay(Path history, Class<?> workflow) throws Exception {
    WorkflowReplayer.replayWorkflowExecution(Files.readString(history), workflow);
  }

  public static class WithAddedStep extends TransferWorkflowImpl {
    @Override
    public void run(UUID transferId) {
      Workflow.sleep(Duration.ofSeconds(1));
      super.run(transferId);
    }
  }

  public static class WithVersionedStep extends TransferWorkflowImpl {
    @Override
    public void run(UUID transferId) {
      if (Workflow.getVersion("added-step", Workflow.DEFAULT_VERSION, 1) == 1) {
        Workflow.sleep(Duration.ofSeconds(1));
      }
      super.run(transferId);
    }
  }
}
