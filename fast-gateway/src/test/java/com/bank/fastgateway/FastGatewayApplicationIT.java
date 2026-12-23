package com.bank.fastgateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class FastGatewayApplicationIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  @Test
  void healthIsUpWhenDatabaseIsReachable() {
    var health = new FastGatewayClient(port).health();

    assertThat(health.status()).isEqualTo(200);
    assertThat(health.json("/status")).isEqualTo("UP");
    assertThat(health.json("/components/db/status")).isEqualTo("UP");
  }

  @Test
  void flywayManagesTheSchema() {
    var historyTables =
        jdbc.sql("SELECT count(*) FROM pg_tables WHERE tablename = 'flyway_schema_history'")
            .query(Integer.class)
            .single();

    assertThat(historyTables).isEqualTo(1);
  }

  /** Bu işler yalnızca gRPC'den yapılır (SPEC 19.3.6). */
  @ParameterizedTest
  @CsvSource({
    "PUT, /payments/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34",
    "GET, /payments/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34"
  })
  void ac61_movedOperationsAreGoneFromRest(String method, String path) {
    assertThat(new FastGatewayClient(port).statusOf(method, path)).isEqualTo(404);
  }
}
