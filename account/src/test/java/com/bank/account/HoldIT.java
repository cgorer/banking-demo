package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class HoldIT {

  /** Yalnızca bu sınıf kullanır; her testten önce 1.000,00 bakiyeyle yeniden kurulur. */
  private static final String IBAN = "TR330006100519786457841326";

  private static final String UNKNOWN_IBAN = "TR540006400000000000002001";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  private AccountClient account;
  private final UUID transferId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    account = new AccountClient(port);
    jdbc.sql("DELETE FROM account WHERE iban IN (?, ?)").params(IBAN, UNKNOWN_IBAN).update();
    openAccount(IBAN, "1000.00");
  }

  @Test
  void placesAHoldWithoutTouchingTheBalance() {
    var response = account.placeHold(transferId, IBAN, "100.00");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/transferId")).isEqualTo(transferId.toString());
    assertThat(response.json("/state")).isEqualTo("HELD");
    assertBalances("1000.00", "100.00", "900.00");
  }

  @Test
  void theWholeAvailableBalanceCanBeHeld() {
    assertThat(account.placeHold(transferId, IBAN, "1000.00").status()).isEqualTo(200);
    assertBalances("1000.00", "1000.00", "0.00");
  }

  @Test
  void ac05_amountAboveTheBalanceIsRejected() {
    var response = account.placeHold(transferId, IBAN, "1000.01");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.json("/code")).isEqualTo("INSUFFICIENT_FUNDS");
    assertBalances("1000.00", "0.00", "1000.00");
  }

  @Test
  void ac05_moneyAlreadyHeldIsNotAvailable() {
    account.placeHold(UUID.randomUUID(), IBAN, "950.00");

    var response = account.placeHold(transferId, IBAN, "100.00");

    assertThat(response.json("/code")).isEqualTo("INSUFFICIENT_FUNDS");
    assertBalances("1000.00", "950.00", "50.00");
  }

  @Test
  void ac06_unknownAccountIsRejected() {
    var response = account.placeHold(transferId, UNKNOWN_IBAN, "100.00");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.json("/code")).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  @Test
  void ac13_ac28_repeatedCallHoldsTheMoneyOnce() {
    var first = account.placeHold(transferId, IBAN, "100.00");
    var second = account.placeHold(transferId, IBAN, "100.00");

    assertThat(first.status()).isEqualTo(200);
    assertThat(second).isEqualTo(first);
    assertBalances("1000.00", "100.00", "900.00");
  }

  @Test
  void ac28_concurrentIdenticalCallsHoldTheMoneyOnce() throws Exception {
    var responses =
        inParallel(IntStream.range(0, 20).mapToObj(i -> hold(transferId, "100.00")).toList());

    assertThat(responses).extracting(AccountClient.Response::status).containsOnly(200);
    assertBalances("1000.00", "100.00", "900.00");
  }

  @Test
  void ac29_insufficientFundsRejectionSurvivesALaterDeposit() {
    var first = account.placeHold(transferId, IBAN, "1000.01");
    jdbc.sql("UPDATE account SET balance = 5000 WHERE iban = ?").param(IBAN).update();

    var second = account.placeHold(transferId, IBAN, "1000.01");

    assertThat(first.status()).isEqualTo(422);
    assertThat(second).isEqualTo(first);
    assertBalances("5000.00", "0.00", "5000.00");
  }

  @Test
  void ac29_accountNotFoundRejectionSurvivesALaterOpening() {
    var first = account.placeHold(transferId, UNKNOWN_IBAN, "100.00");
    openAccount(UNKNOWN_IBAN, "1000.00");

    var second = account.placeHold(transferId, UNKNOWN_IBAN, "100.00");

    assertThat(first.status()).isEqualTo(422);
    assertThat(second).isEqualTo(first);
  }

  @Test
  void ac32_concurrentHoldsNeverExceedTheBalance() throws Exception {
    var responses =
        inParallel(
            IntStream.range(0, 20).mapToObj(i -> hold(UUID.randomUUID(), "100.00")).toList());

    assertThat(responses).filteredOn(r -> r.status() == 200).hasSize(10);
    assertThat(responses)
        .filteredOn(r -> r.status() == 422)
        .hasSize(10)
        .allMatch(r -> r.json("/code").equals("INSUFFICIENT_FUNDS"));
    assertBalances("1000.00", "1000.00", "0.00");
  }

  @Test
  void differentContentForTheSameTransferIsAConflict() {
    var first = account.placeHold(transferId, IBAN, "100.00");

    var otherAmount = account.placeHold(transferId, IBAN, "200.00");
    var otherIban = account.placeHold(transferId, UNKNOWN_IBAN, "100.00");

    assertThat(otherAmount.status()).isEqualTo(409);
    assertThat(otherAmount.json("/code")).isEqualTo("IDEMPOTENCY_CONFLICT");
    assertThat(otherIban.json("/code")).isEqualTo("IDEMPOTENCY_CONFLICT");
    assertThat(account.placeHold(transferId, IBAN, "100.00")).isEqualTo(first);
    assertBalances("1000.00", "100.00", "900.00");
  }

  @Test
  void capturedHoldAnswersWithItsCurrentState() {
    storeHold(IBAN, "100.00", "CAPTURED");

    var response = account.placeHold(transferId, IBAN, "100.00");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/state")).isEqualTo("CAPTURED");
    assertBalances("1000.00", "0.00", "1000.00");
  }

  @ParameterizedTest
  @ValueSource(strings = {"100.00", "200.00"})
  void releasedHoldIsNeverPlacedAgainWhateverTheContent(String amount) {
    storeHold(IBAN, "100.00", "RELEASED");

    var response = account.placeHold(transferId, IBAN, amount);

    assertThat(response.status()).isEqualTo(409);
    assertThat(response.json("/code")).isEqualTo("HOLD_ALREADY_RELEASED");
    assertBalances("1000.00", "0.00", "1000.00");
  }

  @Test
  void ac30_holdArrivingAfterItsReleaseBlocksNothing() {
    storeHold(null, null, "RELEASED");

    var response = account.placeHold(transferId, IBAN, "100.00");

    assertThat(response.status()).isEqualTo(409);
    assertThat(response.json("/code")).isEqualTo("HOLD_ALREADY_RELEASED");
    assertBalances("1000.00", "0.00", "1000.00");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "not json",
        "{\"iban\":\"TR330006100519786457841326\"}",
        "{\"iban\":null,\"amount\":\"100.00\"}",
        "{\"iban\":\"TR340006100519786457841326\",\"amount\":\"100.00\"}",
        "{\"iban\":\"TR330006100519786457841326\",\"amount\":\"0.00\"}",
        "{\"iban\":\"TR330006100519786457841326\",\"amount\":\"-1.00\"}",
        "{\"iban\":\"TR330006100519786457841326\",\"amount\":\"100.001\"}",
        "{\"iban\":\"TR330006100519786457841326\",\"amount\":100.25}"
      })
  void invalidRequestIsRejectedWithoutBeingStored(String body) {
    var before = savedHolds();

    var response = account.sendHold(transferId.toString(), body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedHolds()).isEqualTo(before);
  }

  @ParameterizedTest
  @ValueSource(strings = {"42", "1-1-1-1-1", "7d0f5c3e2a4b4a539c1e0b8f6d1a2c34"})
  void malformedTransferIdIsRejectedWithoutBeingStored(String malformedId) {
    var before = savedHolds();

    var response =
        account.sendHold(malformedId, "{\"iban\":\"%s\",\"amount\":\"100.00\"}".formatted(IBAN));

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
    assertThat(savedHolds()).isEqualTo(before);
    assertBalances("1000.00", "0.00", "1000.00");
  }

  private Callable<AccountClient.Response> hold(UUID id, String amount) {
    return () -> account.placeHold(id, IBAN, amount);
  }

  private static List<AccountClient.Response> inParallel(
      List<Callable<AccountClient.Response>> calls) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var responses = new ArrayList<AccountClient.Response>();
      for (var result : executor.invokeAll(calls)) {
        responses.add(result.get());
      }
      return responses;
    }
  }

  private void assertBalances(String balance, String held, String available) {
    var response = account.getAccount(IBAN);
    assertThat(response.json("/balance")).isEqualTo(balance);
    assertThat(response.json("/held")).isEqualTo(held);
    assertThat(response.json("/available")).isEqualTo(available);
  }

  private void openAccount(String iban, String balance) {
    jdbc.sql("INSERT INTO account (iban, balance) VALUES (?, ?)")
        .params(iban, new BigDecimal(balance))
        .update();
  }

  private void storeHold(String iban, String amount, String state) {
    jdbc.sql(
            """
            INSERT INTO hold (transfer_id, iban, amount, state)
            VALUES (:id, :iban, CAST(:amount AS NUMERIC), :state)
            """)
        .param("id", transferId)
        .param("iban", iban)
        .param("amount", amount)
        .param("state", state)
        .update();
  }

  private int savedHolds() {
    return jdbc.sql("SELECT count(*) FROM hold").query(Integer.class).single();
  }
}
