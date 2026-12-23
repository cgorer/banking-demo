package com.bank.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(InfrastructureTestConfiguration.class)
class NotificationApplicationIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  @Test
  void healthIsUpWhenDatabaseIsReachable() {
    var health = new NotificationHttpClient(port).health();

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

  /** Bildirimler yalnızca Kafka'dan gelir (SPEC 18.3.4). */
  @Test
  void notificationsCannotBeSentOverRest() {
    var path = "/notifications/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34";

    assertThat(new NotificationHttpClient(port).statusOf("PUT", path)).isEqualTo(404);
  }
}
