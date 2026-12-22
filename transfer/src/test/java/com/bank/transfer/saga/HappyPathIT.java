package com.bank.transfer.saga;

import static com.bank.transfer.saga.FakeParticipants.CAPTURE;
import static com.bank.transfer.saga.FakeParticipants.FRAUD_CHECK;
import static com.bank.transfer.saga.FakeParticipants.HOLD;
import static com.bank.transfer.saga.FakeParticipants.NOTIFICATION;
import static com.bank.transfer.saga.FakeParticipants.PAYMENT;
import static com.bank.transfer.saga.FakeParticipants.success;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bank.transfer.PostgresTestConfiguration;
import com.bank.transfer.TransferClient;
import com.github.tomakehurst.wiremock.http.Fault;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Tek işçi: çağrı sırasında görülen açık transaction yalnızca o çağrıyı yapanın olabilir. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {"saga.workers=1", "saga.poll-interval=20ms"})
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class HappyPathIT {

  private static final FakeParticipants PARTICIPANTS = new FakeParticipants();
  private static final String SENDER = "TR060006200000000000001001";
  private static final String RECEIVER = "TR540006400000000000002001";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired SagaWorkers workers;

  private TransferClient transfers;

  @DynamicPropertySource
  static void participants(DynamicPropertyRegistry registry) {
    PARTICIPANTS.register(registry);
  }

  @AfterAll
  static void stopParticipants() {
    PARTICIPANTS.shutdown();
  }

  @BeforeEach
  void setUp() {
    PARTICIPANTS.reset();
    transfers = new TransferClient(port);
  }

  @Test
  void ac01_transferGoesThroughTheFiveStepsInOrder() {
    var id = startTransfer();

    awaitStep(id, "DONE");

    assertThat(PARTICIPANTS.callsFor(id))
        .containsExactly(FRAUD_CHECK, HOLD, PAYMENT, CAPTURE, NOTIFICATION);
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("COMPLETED");
    assertThat(transfer.json("/notificationStatus")).isEqualTo("SENT");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("false");
    assertThat(attempts(id))
        .containsExactly(
            "FRAUD_CHECK 1 SUCCESS",
            "HOLD 1 SUCCESS",
            "FAST_SEND 1 SUCCESS",
            "CAPTURE 1 SUCCESS",
            "NOTIFY 1 SUCCESS");
  }

  @Test
  void transferIsCompletedBeforeTheCustomerIsNotified() {
    var statusDuringCall = new CopyOnWriteArrayList<String>();
    PARTICIPANTS.onCall(call -> {
      var transfer = transfers.get(call.transferId().toString());
      statusDuringCall.add(transfer.json("/status") + " " + transfer.json("/notificationStatus"));
    });

    awaitStep(startTransfer(), "DONE");

    assertThat(statusDuringCall)
        .containsExactly(
            "PENDING PENDING",
            "PENDING PENDING",
            "PENDING PENDING",
            "PENDING PENDING",
            "COMPLETED PENDING");
  }

  @Test
  void attemptIsCommittedAndNoTransactionIsOpenDuringARemoteCall() {
    var startedDuringCall = new CopyOnWriteArrayList<String>();
    var openTransactions = new CopyOnWriteArrayList<Integer>();
    PARTICIPANTS.onCall(call -> {
      startedDuringCall.addAll(
          attempts(call.transferId()).stream().filter(a -> a.endsWith("STARTED")).toList());
      openTransactions.add(
          jdbc.sql(
                  """
                  SELECT count(*) FROM pg_stat_activity
                  WHERE datname = current_database() AND state LIKE 'idle in transaction%'
                  """)
              .query(Integer.class)
              .single());
    });

    awaitStep(startTransfer(), "DONE");

    assertThat(startedDuringCall)
        .containsExactly(
            "FRAUD_CHECK 1 STARTED",
            "HOLD 1 STARTED",
            "FAST_SEND 1 STARTED",
            "CAPTURE 1 STARTED",
            "NOTIFY 1 STARTED");
    assertThat(openTransactions).hasSize(5).containsOnly(0);
  }

  /** Hata yolları eklenene kadar (#13-#16) saga durur; bloke kaldırılmaz, ödeme yinelenmez. */
  @Test
  void paymentWithoutAClearAnswerStopsTheSagaForReview() {
    PARTICIPANTS.answer(PAYMENT, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

    var id = startTransfer();
    awaitStep(id, "MANUAL_REVIEW");

    assertThat(PARTICIPANTS.callsFor(id)).containsExactly(FRAUD_CHECK, HOLD, PAYMENT);
    assertThat(attempts(id)).last().isEqualTo("FAST_SEND 1 UNKNOWN");
    var transfer = transfers.get(id.toString());
    assertThat(transfer.json("/status")).isEqualTo("PENDING");
    assertThat(transfer.json("/attentionRequired")).isEqualTo("true");
  }

  /** Çağrının yapılıp yapılmadığı bilinmiyor; ödeme körlemesine yeniden gönderilmez. */
  @Test
  void interruptedPaymentIsNotSentAgain() {
    var id = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO transfer (id, idempotency_key, sender_iban, receiver_iban, amount,
                                  status, notification_status)
            VALUES (:id, :key, :sender, :receiver, 100, 'PENDING', 'PENDING')
            """)
        .param("id", id)
        .param("key", id.toString())
        .param("sender", SENDER)
        .param("receiver", RECEIVER)
        .update();
    jdbc.sql(
            """
            WITH crashed AS (
                INSERT INTO saga (transfer_id, step, attempt_count, locked_until, version)
                VALUES (:id, 'FAST_SEND', 1, now() + INTERVAL '300 milliseconds', 1)
                RETURNING transfer_id)
            INSERT INTO saga_attempt (transfer_id, step, attempt_no)
            SELECT transfer_id, 'FAST_SEND', 1 FROM crashed
            """)
        .param("id", id)
        .update();

    awaitStep(id, "MANUAL_REVIEW");

    assertThat(PARTICIPANTS.callsFor(id)).isEmpty();
    assertThat(attempts(id)).containsExactly("FAST_SEND 1 UNKNOWN");
  }

  @Test
  void workerSurvivesADatabaseError(CapturedOutput output) {
    jdbc.sql("ALTER TABLE saga_attempt RENAME TO saga_attempt_hidden").update();
    UUID id;
    try {
      id = startTransfer();
      await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> output.getOut().contains("Saga işçisi hata aldı"));
    } finally {
      jdbc.sql("ALTER TABLE saga_attempt_hidden RENAME TO saga_attempt").update();
    }

    awaitStep(id, "DONE");
  }

  @Test
  void shutdownWaitsForTheRunningSaga() {
    PARTICIPANTS.answer(HOLD, success("state", "HELD").withFixedDelay(500));
    var id = startTransfer();
    await().atMost(Duration.ofSeconds(5)).until(() -> attempts(id).contains("HOLD 1 STARTED"));

    workers.stop();
    try {
      assertThat(attempts(id)).contains("HOLD 1 SUCCESS").noneMatch(a -> a.endsWith("STARTED"));
    } finally {
      workers.start();
    }
  }

  private UUID startTransfer() {
    var response = transfers.create(UUID.randomUUID().toString(), SENDER, RECEIVER, "100.00");
    assertThat(response.status()).isEqualTo(202);
    return UUID.fromString(response.json("/transferId"));
  }

  private void awaitStep(UUID transferId, String step) {
    await()
        .atMost(Duration.ofSeconds(5))
        .pollInterval(Duration.ofMillis(20))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql("SELECT step FROM saga WHERE transfer_id = ?")
                        .param(transferId)
                        .query(String.class)
                        .single())
                .isEqualTo(step));
  }

  private List<String> attempts(UUID transferId) {
    return jdbc.sql(
            """
            SELECT step || ' ' || attempt_no || ' ' || outcome FROM saga_attempt
            WHERE transfer_id = ? ORDER BY started_at
            """)
        .param(transferId)
        .query(String.class)
        .list();
  }
}
