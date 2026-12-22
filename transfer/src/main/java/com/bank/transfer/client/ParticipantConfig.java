package com.bank.transfer.client;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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

  @Bean
  FraudClient fraudClient(HttpClient http, ParticipantProperties properties) {
    return new FraudClient(new ParticipantHttp(http, properties.fraud()));
  }

  @Bean
  AccountClient accountClient(HttpClient http, ParticipantProperties properties) {
    return new AccountClient(new ParticipantHttp(http, properties.account()));
  }

  @Bean
  FastGatewayClient fastGatewayClient(HttpClient http, ParticipantProperties properties) {
    return new FastGatewayClient(new ParticipantHttp(http, properties.fastGateway()));
  }

  @Bean
  NotificationClient notificationClient(HttpClient http, ParticipantProperties properties) {
    return new NotificationClient(new ParticipantHttp(http, properties.notification()));
  }
}
