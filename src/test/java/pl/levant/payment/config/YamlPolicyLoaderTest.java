package pl.levant.payment.config;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.Currency;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import pl.levant.payment.PaymentPolicy;
import pl.levant.payment.config.YamlPolicyLoader.RejectedPolicy;

class YamlPolicyLoaderTest {

  private static final String VALID =
      """
      currency: GBP
      maxAmountMinor: 10000
      minVerificationScore: 70
      evaluationTimeout: 500ms
      """;

  @Test
  void givenValidPolicy_whenLoading_thenParsesDomainValues() {
    // given
    var loader = new YamlPolicyLoader(() -> new ByteArrayInputStream(VALID.getBytes(UTF_8)));

    // when
    PaymentPolicy policy = loader.load();

    // then
    assertThat(policy)
        .isEqualTo(
            new PaymentPolicy(Currency.getInstance("GBP"), 10000, 70, Duration.ofMillis(500)));
  }

  @ParameterizedTest
  @MethodSource("invalidPolicies")
  void givenInvalidPolicy_whenLoading_thenRejectsCandidate(String yaml) {
    // given
    var loader = new YamlPolicyLoader(() -> new ByteArrayInputStream(yaml.getBytes(UTF_8)));

    // when
    Throwable rejection = catchThrowable(loader::load);

    // then
    assertThat(rejection).isInstanceOf(RejectedPolicy.class);
  }

  static Stream<String> invalidPolicies() {
    return Stream.of(
        VALID + "currency: GBP",
        VALID.replace("currency: GBP", "currency: XXX"),
        VALID.replace("maxAmountMinor: 10000", "maxAmountMinor: 10000.25"),
        VALID.replace("minVerificationScore: 70", "minVerificationScore: 101"),
        VALID.replace("evaluationTimeout: 500ms", "evaluationTimeout: 0ms"),
        VALID.replace("evaluationTimeout: 500ms", "evaluationTimeout: 45s"),
        VALID + "typo: false",
        VALID + "---\ncurrency: USD");
  }
}
