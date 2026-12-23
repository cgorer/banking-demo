package com.bank.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.transfer.client.ParticipantProperties.Endpoint;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/** {@code application.yml} varsayılanları SPEC 1, 4.4 ve 19.3.5 ile aynıdır. */
@ImportAutoConfiguration({SslAutoConfiguration.class, GrpcClientAutoConfiguration.class})
@SpringBootTest(classes = ParticipantConfig.class, webEnvironment = WebEnvironment.NONE)
class ParticipantPropertiesTest {

  @Autowired ParticipantProperties properties;
  @Autowired GrpcClientProperties grpcChannels;

  @Test
  void defaultsMatchTheSpec() {
    assertThat(properties)
        .isEqualTo(
            new ParticipantProperties(
                Duration.ofSeconds(1),
                new Endpoint(Duration.ofSeconds(2)),
                new Endpoint(Duration.ofSeconds(2)),
                new Endpoint(Duration.ofSeconds(5)),
                new Endpoint(Duration.ofSeconds(5))));
    assertThat(grpcChannels.getChannel().get("account").getTarget())
        .isEqualTo("dns:///localhost:9182");
    assertThat(grpcChannels.getChannel().get("fraud").getTarget())
        .isEqualTo("dns:///localhost:9282");
    assertThat(grpcChannels.getChannel().get("fast-gateway").getTarget())
        .isEqualTo("dns:///localhost:9382");
    assertThat(grpcChannels.getChannel().get("stock").getTarget())
        .isEqualTo("dns:///localhost:9582");
  }
}
