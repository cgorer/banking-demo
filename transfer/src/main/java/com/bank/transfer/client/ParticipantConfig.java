package com.bank.transfer.client;

import com.bank.transfer.client.ParticipantProperties.Endpoint;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.channel.ChannelOption;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GlobalClientInterceptor;
import org.springframework.grpc.client.GrpcChannelBuilderCustomizer;
import org.springframework.grpc.client.GrpcChannelFactory;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ParticipantProperties.class)
class ParticipantConfig {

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

  @Bean
  FraudClient fraudClient(GrpcChannelFactory channels, ParticipantProperties properties) {
    return new FraudClient(grpc(channels, "fraud", "bank.fraud", properties, properties.fraud()));
  }

  @Bean
  AccountClient accountClient(GrpcChannelFactory channels, ParticipantProperties properties) {
    return new AccountClient(
        grpc(channels, "account", "bank.account", properties, properties.account()));
  }

  @Bean
  FastGatewayClient fastGatewayClient(
      GrpcChannelFactory channels, ParticipantProperties properties) {
    return new FastGatewayClient(
        grpc(channels, "fast-gateway", "bank.fastgateway", properties, properties.fastGateway()));
  }

  @Bean
  StockClient stockClient(GrpcChannelFactory channels, ParticipantProperties properties) {
    return new StockClient(grpc(channels, "stock", "bank.stock", properties, properties.stock()));
  }

  /** Kanalın adresi {@code spring.grpc.client.channel.<ad>.target}'dır; kanalı Spring kapatır. */
  private static ParticipantGrpc grpc(
      GrpcChannelFactory channels,
      String channel,
      String errorDomain,
      ParticipantProperties properties,
      Endpoint endpoint) {
    return new ParticipantGrpc(
        channels.createChannel(channel),
        errorDomain,
        properties.connectTimeout(),
        endpoint.responseTimeout());
  }
}
