package com.bank.transfer.workflow;

import static com.bank.transfer.workflow.FakeParticipants.CAPTURE;
import static com.bank.transfer.workflow.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.workflow.FakeParticipants.HOLD;
import static com.bank.transfer.workflow.FakeParticipants.PAYMENT;
import static com.bank.transfer.workflow.FakeParticipants.QUERY;
import static com.bank.transfer.workflow.FakeParticipants.STORED_ACCEPTANCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bank.transfer.TransferClient;
import com.bank.transfer.workflow.TransferProcesses.Instance;
import io.temporal.api.history.v1.HistoryEvent;
import io.temporal.client.WorkflowClient;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** İki {@code transfer} süreci aynı veritabanını ve aynı Temporal'ı paylaşır (SPEC 14, AC-36). */
class TwoInstancesIT {

  private static final TransferProcesses TRANSFER = new TransferProcesses();
  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();

  private static final List<String> ONCE_EACH = List.of(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE);

  private Instance first;
  private Instance second;

  @BeforeAll
  static void startInfrastructure() throws Exception {
    // Bekletilen ödeme cevapları, bütün ödemeler yakalanana kadar zaman aşımına uğramasın.
    TRANSFER.startInfrastructure(PARTICIPANTS, "--participants.fast-gateway.response-timeout=30s");
  }

  @AfterAll
  static void stop() {
    TRANSFER.stop();
    PARTICIPANTS.shutdown();
  }

  @BeforeEach
  void startInstances() throws Exception {
    PARTICIPANTS.reset();
    first = TRANSFER.start("two-instances-first");
    second = TRANSFER.start("two-instances-second");
    // Worker uygulamadan sonra başlar; beklenmezse bütün işi öteki örnek bitirebilir.
    first.awaitLog("Temporal worker'ı başladı");
    second.awaitLog("Temporal worker'ı başladı");
  }

  @AfterEach
  void stopInstances() throws Exception {
    first.process().destroyForcibly().waitFor();
    second.process().destroyForcibly().waitFor();
  }

  @Test
  void ac36_fiftyTransfersAreSharedAndEachIsPaidOnce() throws Exception {
    var ids = createConcurrently(50);

    awaitCompleted(ids);

    assertThat(ids).allSatisfy(id -> assertThat(PARTICIPANTS.callsFor(id)).isEqualTo(ONCE_EACH));
    assertThat(workersOf(ids)).as("işi paylaşan örnekler").hasSize(2);
  }

  /** Kapanan örnek elindeki çağrıların cevabını bekler; ödemelerin sonucu belirsiz kalmaz. */
  @Test
  void closedInstanceFinishesItsCallsAndTheOtherCompletesTheTransfers() throws Exception {
    var answers = new CountDownLatch(1);
    try {
      var ids = saveAndWaitUntilPaymentsAreSent(answers);

      first.process().destroy();
      first.awaitLog("Commencing graceful shutdown");
      answers.countDown();
      assertThat(first.process().waitFor(30, TimeUnit.SECONDS)).as("örnek kapandı").isTrue();

      awaitCompleted(ids);
      assertThat(ids).allSatisfy(id -> assertThat(PARTICIPANTS.callsFor(id)).isEqualTo(ONCE_EACH));
      assertThat(workersOf(ids)).as("işi paylaşan örnekler").hasSize(2);
    } finally {
      answers.countDown();
    }
  }

  /** Cevaplar ölen örneğe hiç ulaşmaz; diğeri ödemeyi yeniden göndermeden önce sorar. */
  @Test
  void killedInstancesTransfersAreCompletedByTheOther() throws Exception {
    var answers = new CountDownLatch(1);
    try {
      PARTICIPANTS.answer(QUERY, STORED_ACCEPTANCE);
      var ids = saveAndWaitUntilPaymentsAreSent(answers);

      first.process().destroyForcibly().waitFor();
      answers.countDown();

      awaitCompleted(ids);
      // İki yolun da görülmesi, ölen örneğin elinde gerçekten iş olduğunu gösterir.
      var askedFirst = List.of(FRAUD_CHECK, HOLD, PAYMENT, QUERY, CAPTURE);
      assertThat(ids.stream().map(PARTICIPANTS::callsFor).distinct())
          .containsExactlyInAnyOrder(ONCE_EACH, askedFirst);
    } finally {
      answers.countDown();
    }
  }

  /** İki örnek de ödeme isteklerini göndermiş, {@code answers} açılana kadar cevap bekliyordur. */
  private static List<UUID> saveAndWaitUntilPaymentsAreSent(CountDownLatch answers)
      throws InterruptedException {
    var ids = Stream.generate(UUID::randomUUID).limit(20).toList();
    var sent = new CountDownLatch(ids.size());
    PARTICIPANTS.onCall(call -> {
      if (call.operation().equals(PAYMENT)) {
        sent.countDown();
        awaitQuietly(answers);
      }
    });
    ids.forEach(TRANSFER::save);
    assertThat(sent.await(30, TimeUnit.SECONDS)).as("ödemeler yolda").isTrue();
    return ids;
  }

  private List<UUID> createConcurrently(int count) throws Exception {
    var clients = List.of(new TransferClient(first.port()), new TransferClient(second.port()));
    var responses = new ArrayList<Future<UUID>>();
    try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var i = 0; i < count; i++) {
        var client = clients.get(i % clients.size());
        responses.add(requests.submit(() -> create(client)));
      }
    }
    var ids = new ArrayList<UUID>();
    for (var response : responses) {
      ids.add(response.get());
    }
    return ids;
  }

  private static UUID create(TransferClient client) {
    var response =
        client.create(
            UUID.randomUUID().toString(),
            "TR060006200000000000001001",
            "TR540006400000000000002001",
            "100.00");
    assertThat(response.status()).isEqualTo(202);
    return UUID.fromString(response.json("/transferId"));
  }

  private static void awaitCompleted(List<UUID> ids) {
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(ids)
                .allSatisfy(
                    id -> assertThat(TRANSFER.stateOf(id)).isEqualTo("COMPLETED - 1 olay")));
  }

  /** Temporal her adımı hangi sürecin aldığını geçmişe yazar. */
  private static Set<String> workersOf(List<UUID> ids) {
    var connection =
        WorkflowServiceStubs.newServiceStubs(
            WorkflowServiceStubsOptions.newBuilder().setTarget(TRANSFER.temporalAddress()).build());
    try {
      var temporal = WorkflowClient.newInstance(connection);
      var workers = new HashSet<String>();
      for (var id : ids) {
        temporal.fetchHistory(TransferWorkflow.idFor(id)).getEvents().stream()
            .filter(HistoryEvent::hasActivityTaskStartedEventAttributes)
            .map(event -> event.getActivityTaskStartedEventAttributes().getIdentity())
            .forEach(workers::add);
      }
      return workers;
    } finally {
      connection.shutdown();
    }
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
