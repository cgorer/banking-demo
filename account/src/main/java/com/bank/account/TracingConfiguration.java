package com.bank.account;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import net.ttddyy.observation.tracing.DataSourceBaseContext;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** Nelerin izleneceği (SPEC 22.3.9). */
@Configuration(proxyBeanMethods = false)
class TracingConfiguration {

  @Bean
  ObservationRegistryCustomizer<ObservationRegistry> tracedWork() {
    return registry ->
        registry
            .observationConfig()
            .observationPredicate((name, context) -> isTraced(context, registry))
            .observationFilter(TracingConfiguration::withoutUrl);
  }

  /** Hesap sorgusunun adresi IBAN taşır; ize yalnızca kalıbı ({@code /accounts/{iban}}) yazılır. */
  private static Observation.Context withoutUrl(Observation.Context context) {
    if (context instanceof ServerRequestObservationContext) {
      context.removeHighCardinalityKeyValue("http.url");
    }
    return context;
  }

  /** Sağlık sorguları izlenmez; SQL yalnızca izlenen bir işin parçasıysa izlenir. */
  private static boolean isTraced(Observation.Context context, ObservationRegistry registry) {
    return switch (context) {
      case ServerRequestObservationContext http ->
          !http.getCarrier().getRequestURI().startsWith("/actuator");
      case DataSourceBaseContext sql -> isTracing(registry.getCurrentObservation());
      default -> true;
    };
  }

  /** Elenen iş de "şu anki gözlem" olarak kalır, ama boştur. */
  private static boolean isTracing(Observation current) {
    return current != null && !current.isNoop();
  }
}
