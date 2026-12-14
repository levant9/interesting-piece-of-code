package pl.levant.payment.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import pl.levant.payment.PaymentDecisionService;
import pl.levant.payment.PaymentPolicyStore;
import pl.levant.payment.idempotency.IdempotencyStore;
import pl.levant.payment.idempotency.IdempotentPaymentEvaluation;
import pl.levant.payment.provider.SimulatedChecks;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
  PaymentBeans.PolicySettings.class,
  PaymentBeans.Simulation.class,
  PaymentBeans.Idempotency.class
})
class PaymentBeans {

  @Bean
  PolicySource paymentPolicySource(ResourceLoader resources, PolicySettings settings) {
    String location = settings.policyLocation();
    if (location.startsWith("classpath:") || location.startsWith("file:")) {
      return new ResourcePolicySource(resources.getResource(location));
    }
    if (location.startsWith("https:") || location.startsWith("http:")) {
      return new HttpPolicySource(URI.create(location), settings.policyFetchTimeout());
    }
    throw new IllegalArgumentException(
        "Policy location must start with classpath:, file:, https: or http:");
  }

  @Bean
  PaymentPolicyStore paymentPolicyStore(PolicySource source) {
    var loader = new YamlPolicyLoader(source);
    return new PaymentPolicyStore(loader::load);
  }

  @Bean
  PaymentDecisionService decisionService(
      PaymentPolicyStore policies, Simulation settings, MeterRegistry meters) {
    var simulatedProviders =
        new SimulatedChecks(
            settings.scoreLatency(),
            settings.merchantLatency(),
            settings.failScore(),
            settings.failMerchant());
    var meteredProviders =
        new MeteredPaymentProviders(simulatedProviders, simulatedProviders, meters);
    return new PaymentDecisionService(policies, meteredProviders, meteredProviders);
  }

  @Bean
  IdempotentPaymentEvaluation paymentEvaluation(
      PaymentDecisionService decisionService, Idempotency settings) {
    return new IdempotentPaymentEvaluation(
        decisionService, new IdempotencyStore(settings.maxEntries(), settings.retention()));
  }

  @ConfigurationProperties("payment.idempotency")
  record Idempotency(int maxEntries, Duration retention) {}

  @ConfigurationProperties("payment")
  record PolicySettings(String policyLocation, Duration policyFetchTimeout) {}

  @ConfigurationProperties("payment.simulation")
  record Simulation(
      Duration scoreLatency, Duration merchantLatency, boolean failScore, boolean failMerchant) {}
}
