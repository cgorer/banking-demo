package com.bank.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transfer.domain.Amount;
import com.bank.transfer.domain.Iban;
import com.bank.transfer.domain.IdempotencyKey;
import com.bank.transfer.domain.TransferOrder;
import com.bank.transfer.service.TransferService;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "saga.workers=0")
@Import(PostgresTestConfiguration.class)
class TransferApiIT {

  private static final String SENDER = "TR060006200000000000001001";
  private static final String RECEIVER = "TR540006400000000000002001";
  private static final String VALID_BODY =
      "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"100.00\"}"
          .formatted(SENDER, RECEIVER);

  private static final String TOO_LONG_KEY =
      "0123456789012345678901234567890123456789012345678901234567890123456789"
          + "0123456789012345678901234567890";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired TransferService service;

  private TransferClient transfers;
  private final String key = UUID.randomUUID().toString();

  @BeforeEach
  void setUp() {
    jdbc.sql("DELETE FROM saga").update();
    jdbc.sql("DELETE FROM transfer").update();
    transfers = new TransferClient(port);
  }

  @Test
  void newTransferIsAcceptedAsPending() {
    var response = transfers.create(key, SENDER, RECEIVER, "100.00");

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.json("/senderIban")).isEqualTo(SENDER);
    assertThat(response.json("/receiverIban")).isEqualTo(RECEIVER);
    assertThat(response.json("/amount")).isEqualTo("100.00");
    assertThat(response.json("/status")).isEqualTo("PENDING");
    assertThat(response.json("/notificationStatus")).isEqualTo("PENDING");
    assertThat(response.json("/attentionRequired")).isEqualTo("false");
  }

  @Test
  void newTransferStartsASagaReadyForFraudCheck() {
    var transferId = transfers.create(key, SENDER, RECEIVER, "100.00").json("/transferId");

    var readySagas =
        jdbc.sql(
                """
                SELECT count(*) FROM saga
                WHERE transfer_id = ? AND step = 'FRAUD_CHECK' AND attempt_count = 0
                  AND next_attempt_at <= now() AND locked_until IS NULL
                """)
            .param(UUID.fromString(transferId))
            .query(Integer.class)
            .single();
    assertThat(readySagas).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({"100,100.00", "100.5,100.50", "0.01,0.01", "50000.01,50000.01"})
  void amountIsReturnedWithTwoDecimals(String requested, String returned) {
    var response = transfers.create(key, SENDER, RECEIVER, requested);

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.json("/amount")).isEqualTo(returned);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "not json",
        "{\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\"}",
        "{\"senderIban\":\"TR070006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR550006400000000000002001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR060006200000000000001001\",\"amount\":\"100.00\"}",
        "{\"senderIban\":\"TR060006200000000000001001\",\"receiverIban\":\"TR540006400000000000002001\",\"amount\":100.25}"
      })
  void ac02_invalidBodyIsRejectedWithoutBeingStored(String body) {
    assertRejectedWithoutRecord(transfers.send(key, body));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "0.00", "-1", "-1.00", "100.001", "1,5", "1e3", "01", ""})
  void ac02_invalidAmountIsRejectedWithoutBeingStored(String amount) {
    assertRejectedWithoutRecord(transfers.create(key, SENDER, RECEIVER, amount));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", TOO_LONG_KEY})
  void ac02_missingOrInvalidIdempotencyKeyIsRejected(String invalidKey) {
    assertRejectedWithoutRecord(transfers.send(invalidKey, VALID_BODY));
  }

  @Test
  void longestAllowedIdempotencyKeyIsAccepted() {
    assertThat(transfers.send("k".repeat(100), VALID_BODY).status()).isEqualTo(202);
  }

  @ParameterizedTest
  @ValueSource(strings = {"100.00", "100", "100.0"})
  void ac25_repeatedRequestReturnsTheFirstTransfer(String sameAmount) {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");

    var second = transfers.create(key, SENDER, RECEIVER, sameAmount);

    assertThat(second).isEqualTo(first);
    assertThat(count("transfer")).isEqualTo(1);
    assertThat(count("saga")).isEqualTo(1);
  }

  @Test
  void ac25_repeatedRequestReturnsTheCurrentStatus() {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");
    jdbc.sql("UPDATE transfer SET status = 'REJECTED', failure_code = 'INSUFFICIENT_FUNDS'")
        .update();

    var second = transfers.create(key, SENDER, RECEIVER, "100.00");

    assertThat(second.status()).isEqualTo(202);
    assertThat(second.json("/transferId")).isEqualTo(first.json("/transferId"));
    assertThat(second.json("/status")).isEqualTo("REJECTED");
    assertThat(second.json("/failureCode")).isEqualTo("INSUFFICIENT_FUNDS");
  }

  @Test
  void sameContentWithAnotherKeyIsANewTransfer() {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");
    var second = transfers.create(key + "-2", SENDER, RECEIVER, "100.00");

    assertThat(second.json("/transferId")).isNotEqualTo(first.json("/transferId"));
    assertThat(count("saga")).isEqualTo(2);
  }

  @Test
  void transferIsNotStoredWhenItsSagaCannotBeStored() {
    jdbc.sql("ALTER TABLE saga ADD CONSTRAINT no_new_saga CHECK (false)").update();
    try {
      var order = new TransferOrder(new Iban(SENDER), new Iban(RECEIVER), Amount.parse("100.00"));

      assertThatThrownBy(() -> service.create(new IdempotencyKey(key), order))
          .isInstanceOf(DataIntegrityViolationException.class);

      assertThat(count("transfer")).isZero();
    } finally {
      jdbc.sql("ALTER TABLE saga DROP CONSTRAINT no_new_saga").update();
    }
  }

  @Test
  void ac26_concurrentRequestsWithTheSameKeyStartOneSaga() throws Exception {
    Callable<TransferClient.Response> call =
        () -> transfers.create(key, SENDER, RECEIVER, "100.00");
    var transferIds = new HashSet<String>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = executor.invokeAll(IntStream.range(0, 20).mapToObj(i -> call).toList());

      for (var result : results) {
        assertThat(result.get().status()).isEqualTo(202);
        transferIds.add(result.get().json("/transferId"));
      }
    }
    assertThat(transferIds).hasSize(1);
    assertThat(count("transfer")).isEqualTo(1);
    assertThat(count("saga")).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({
    SENDER + "," + RECEIVER + ",200.00",
    SENDER + ",TR270006400000000000002002,100.00",
    "TR330006100519786457841326," + RECEIVER + ",100.00"
  })
  void ac27_sameKeyWithDifferentContentIsAConflict(String sender, String receiver, String amount) {
    var first = transfers.create(key, SENDER, RECEIVER, "100.00");

    var second = transfers.create(key, sender, receiver, amount);

    assertThat(second.status()).isEqualTo(409);
    assertThat(second.json("/code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(transfers.get(first.json("/transferId")).body()).isEqualTo(first.body());
    assertThat(count("transfer")).isEqualTo(1);
  }

  @Test
  void getReturnsTheCurrentStateOfTheTransfer() {
    var created = transfers.create(key, SENDER, RECEIVER, "100.00");
    jdbc.sql("UPDATE transfer SET status = 'COMPLETED', notification_status = 'SENT'").update();
    jdbc.sql("UPDATE saga SET attention_required = true").update();

    var response = transfers.get(created.json("/transferId"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/transferId")).isEqualTo(created.json("/transferId"));
    assertThat(response.json("/status")).isEqualTo("COMPLETED");
    assertThat(response.json("/notificationStatus")).isEqualTo("SENT");
    assertThat(response.json("/attentionRequired")).isEqualTo("true");
  }

  @Test
  void unknownTransferIsNotFound() {
    var response = transfers.get(UUID.randomUUID().toString());

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.json("/code")).isEqualTo("TRANSFER_NOT_FOUND");
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1"})
  void malformedTransferIdIsRejected(String malformedId) {
    var response = transfers.get(malformedId);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  private void assertRejectedWithoutRecord(TransferClient.Response response) {
    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(count("transfer")).isZero();
    assertThat(count("saga")).isZero();
  }

  private int count(String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }
}
