package com.bank.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "spring.temporal.start-workers=false")
@Import(InfrastructureTestConfiguration.class)
class TransferApplicationIT {

  @LocalServerPort int port;

  @Test
  void healthIsUpWhenDatabaseIsReachable() {
    var health = new TransferClient(port).health();

    assertThat(health.status()).isEqualTo(200);
    assertThat(health.json("/status")).isEqualTo("UP");
    assertThat(health.json("/components/db/status")).isEqualTo("UP");
  }
}
