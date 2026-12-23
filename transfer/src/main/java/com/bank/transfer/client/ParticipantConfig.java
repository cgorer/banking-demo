package com.bank.transfer.client;

import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.channel.ChannelOption;
import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GlobalClientInterceptor;
import org.springframework.grpc.client.GrpcChannelBuilderCustomizer;
import org.springframework.grpc.client.GrpcChannelFactory;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ParticipantProperties.class)
class ParticipantConfig {

  /**
   * JDK istemcisi kopan bağlantıda GET'i kendiliğinden bir kez daha gönderir; tekrar kararı saga'ya
   * aittir (SPEC 4.4). JDK bu değeri JVM'deki ilk HTTP isteğinde okur ve bir daha bakmaz, bu yüzden
   * istemci kurulmadan önce ayarlanır.
   */
  static {
    System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
  }

  @Bean
  HttpClient participantHttpClient(ParticipantProperties properties) {
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(properties.connectTimeout())
        .build();
  }

  /** Katılımcılara açılan bütün gRPC kanallarının ayarı (SPEC 19.3.4). */
  @Bean
  GrpcChannelBuilderCustomizer<NettyChannelBuilder> participantChannels(
      ParticipantProperties properties) {
    var connectTimeout = (int) properties.connectTimeout().toMillis();
    return (name, channel) ->
        channel
            .withOption(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeout)
            .defaultLoadBalancingPolicy("round_robin")
            // Tekrar kararı saga'ya aittir (SPEC 4.4).
            .disableRetry();
  }

  @Bean
  @GlobalClientInterceptor
  TransferIdInterceptor transferIdInterceptor() {
    return new TransferIdInterceptor();
  }

  /** Kanalın adresi {@code spring.grpc.client.channel.fraud.target}'dır; kanalı Spring kapatır. */
  @Bean
  FraudClient fraudClient(GrpcChannelFactory channels, ParticipantProperties properties) {
    return new FraudClient(
        new ParticipantGrpc(
            channels.createChannel("fraud"),
            "bank.fraud",
            properties.connectTimeout(),
            properties.fraud().responseTimeout()));
  }

  @Bean
  AccountClient accountClient(HttpClient http, ParticipantProperties properties) {
    return new AccountClient(new ParticipantHttp(http, properties.account()));
  }

  @Bean
  FastGatewayClient fastGatewayClient(HttpClient http, ParticipantProperties properties) {
    return new FastGatewayClient(new ParticipantHttp(http, properties.fastGateway()));
  }
}
