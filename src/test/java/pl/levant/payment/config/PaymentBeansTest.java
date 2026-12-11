package pl.levant.payment.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PaymentBeansTest {

  @Test
  void givenZeroPolicyFetchTimeout_whenConfiguringAnHttpSource_thenStartupRejectsIt() {
    // given
    ApplicationContextRunner context =
        new ApplicationContextRunner()
            .withUserConfiguration(PaymentBeans.class)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withPropertyValues(
                "payment.policy-location=http://127.0.0.1:1/policy",
                "payment.policy-fetch-timeout=0ms");

    // when
    context.run(
        application -> {
          // then
          assertThat(application.getStartupFailure())
              .hasRootCauseInstanceOf(IllegalArgumentException.class)
              .hasStackTraceContaining("payment.policy-fetch-timeout must be positive");
        });
  }
}
