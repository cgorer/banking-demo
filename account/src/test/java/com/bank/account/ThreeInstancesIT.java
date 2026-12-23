package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Üç {@code account} örneği tek veritabanını paylaşır; bakiyeyi yalnızca veritabanının satır kilidi
 * korur (SPEC-hisse 3). Her örneğin kendi bağlantı havuzu ve gRPC portu vardır.
 */
@Testcontainers
class ThreeInstancesIT {

  private static final String IBAN = "TR920006200000000000001005";

  @Container
  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

  private static final List<ConfigurableApplicationContext> INSTANCES = new ArrayList<>();
  private static final List<HoldGrpcClient> CLIENTS = new ArrayList<>();
  private static JdbcClient jdbc;

  @BeforeAll
  static void startInstances() {
    for (var i = 0; i < 3; i++) {
      var instance =
          new SpringApplicationBuilder(AccountApplication.class)
              .run(
                  "--server.port=0",
                  "--spring.grpc.server.port=0",
                  "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                  "--spring.datasource.username=" + POSTGRES.getUsername(),
                  "--spring.datasource.password=" + POSTGRES.getPassword());
      INSTANCES.add(instance);
      var port = instance.getEnvironment().getRequiredProperty("local.grpc.server.port", int.class);
      CLIENTS.add(new HoldGrpcClient(port));
    }
    jdbc =
        JdbcClient.create(
            new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
  }

  @AfterAll
  static void stopInstances() {
    CLIENTS.forEach(HoldGrpcClient::close);
    INSTANCES.forEach(ConfigurableApplicationContext::close);
  }

  @BeforeEach
  void openAccount() {
    jdbc.sql("DELETE FROM hold").update();
    jdbc.sql(
            """
            INSERT INTO account (iban, balance) VALUES (?, 1000)
            ON CONFLICT (iban) DO UPDATE SET balance = 1000, held = 0
            """)
        .param(IBAN)
        .update();
  }

  @RepeatedTest(10)
  void ac51_sameHoldOnEveryInstanceIsPlacedOnce() throws Exception {
    var id = UUID.randomUUID();

    var answers = together(3, i -> CLIENTS.get(i).place(id, IBAN, "100.00"));

    assertThat(answers).containsExactly("PLACED", "PLACED", "PLACED");
    assertThat(holds("HELD")).isEqualTo(1);
    assertAccount("1000.00", "100.00");
  }

  @RepeatedTest(10)
  void ac51_sameRejectionComesFromEveryInstance() throws Exception {
    var id = UUID.randomUUID();

    var answers = together(3, i -> CLIENTS.get(i).place(id, IBAN, "1000.01"));

    assertThat(answers).containsOnly("INSUFFICIENT_FUNDS");
    assertThat(holds("REJECTED")).isEqualTo(1);
    assertAccount("1000.00", "0.00");
  }

  @RepeatedTest(5)
  void instancesTogetherNeverHoldMoreThanTheBalance() throws Exception {
    var answers = together(60, i -> CLIENTS.get(i % 3).place(UUID.randomUUID(), IBAN, "100.00"));

    assertThat(Collections.frequency(answers, "PLACED")).isEqualTo(10);
    assertThat(Collections.frequency(answers, "INSUFFICIENT_FUNDS")).isEqualTo(50);
    assertAccount("1000.00", "1000.00");
  }

  /** Aynı bloke için capture ve release yarışır; o sırada aynı hesaba yeni blokeler gelir. */
  @Test
  void holdsCapturesAndReleasesOnDifferentInstancesNeitherDeadlockNorLoseMoney() throws Exception {
    jdbc.sql("UPDATE account SET balance = 100000 WHERE iban = ?").param(IBAN).update();
    for (var round = 0; round < 20; round++) {
      var ids = new ArrayList<UUID>();
      for (var i = 0; i < 10; i++) {
        ids.add(UUID.randomUUID());
        CLIENTS.get(i % 3).place(ids.get(i), IBAN, "10.00");
      }

      var answers =
          together(
              30,
              i -> {
                var id = ids.get(i / 3);
                return switch (i % 3) {
                  case 0 -> CLIENTS.get(i / 3 % 3).capture(id);
                  case 1 -> CLIENTS.get((i / 3 + 1) % 3).release(id);
                  default -> CLIENTS.get((i / 3 + 2) % 3).place(UUID.randomUUID(), IBAN, "1.00");
                };
              });

      for (var i = 0; i < 30; i += 3) {
        assertThat(answers.subList(i, i + 2))
            .isIn(
                List.of("CAPTURED", "FAILED_PRECONDITION HOLD_ALREADY_CAPTURED"),
                List.of("FAILED_PRECONDITION HOLD_ALREADY_RELEASED", "RELEASED"));
        assertThat(answers.get(i + 2)).isEqualTo("PLACED");
      }
    }

    var captured = new BigDecimal("10.00").multiply(BigDecimal.valueOf(holds("CAPTURED")));
    assertThat(holds("CAPTURED") + holds("RELEASED")).isEqualTo(200);
    assertAccount(new BigDecimal("100000.00").subtract(captured).toPlainString(), "200.00");
  }

  private interface NumberedCall {
    String run(int number) throws Exception;
  }

  /** Çağrılar aynı anda serbest bırakılır; cevaplar numara sırasındadır. */
  private static List<String> together(int count, NumberedCall call) throws Exception {
    var start = new CyclicBarrier(count);
    var calls = new ArrayList<Callable<String>>();
    for (var i = 0; i < count; i++) {
      var number = i;
      calls.add(() -> {
        start.await();
        return call.run(number);
      });
    }
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var answers = new ArrayList<String>();
      for (var answer : executor.invokeAll(calls)) {
        answers.add(answer.get());
      }
      return answers;
    }
  }

  private static int holds(String state) {
    return jdbc.sql("SELECT count(*) FROM hold WHERE state = ?")
        .param(state)
        .query(Integer.class)
        .single();
  }

  private static void assertAccount(String balance, String held) {
    assertThat(
            jdbc.sql("SELECT balance || ' ' || held FROM account WHERE iban = ?")
                .param(IBAN)
                .query(String.class)
                .single())
        .isEqualTo(balance + " " + held);
  }
}
