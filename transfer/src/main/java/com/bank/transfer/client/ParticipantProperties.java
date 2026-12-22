package com.bank.transfer.client;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("participants")
record ParticipantProperties(
    Duration connectTimeout,
    Endpoint account,
    Endpoint fraud,
    Endpoint fastGateway,
    Endpoint notification) {

  record Endpoint(String baseUrl, Duration responseTimeout) {}
}
