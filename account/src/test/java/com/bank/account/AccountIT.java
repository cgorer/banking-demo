package com.bank.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class AccountIT {

  private static final String SAMPLE_IBAN = "TR060006200000000000001001";
  private static final String UNKNOWN_IBAN = "TR540006400000000000002001";

  @LocalServerPort int port;

  @Test
  void returnsTheSampleAccount() {
    var response = new AccountClient(port).getAccount(SAMPLE_IBAN);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json("/iban")).isEqualTo(SAMPLE_IBAN);
    assertThat(response.json("/balance")).isEqualTo("1000.00");
    assertThat(response.json("/held")).isEqualTo("0.00");
    assertThat(response.json("/available")).isEqualTo("1000.00");
  }

  @Test
  void unknownAccountIsNotFound() {
    var response = new AccountClient(port).getAccount(UNKNOWN_IBAN);

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.json("/code")).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  @Test
  void malformedIbanIsRejected() {
    var response = new AccountClient(port).getAccount("TR070006200000000000001001");

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json("/code")).isEqualTo("INVALID_REQUEST");
  }

  /** Bu işler yalnızca gRPC'den yapılır (SPEC 19.3.6). */
  @ParameterizedTest
  @CsvSource({
    "PUT, /holds/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34",
    "POST, /holds/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34/capture",
    "POST, /holds/7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34/release"
  })
  void ac61_movedOperationsAreGoneFromRest(String method, String path) {
    assertThat(new AccountClient(port).statusOf(method, path)).isEqualTo(404);
  }
}
