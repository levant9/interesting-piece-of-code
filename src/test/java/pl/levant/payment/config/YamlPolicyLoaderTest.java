package pl.levant.payment.config;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Currency;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import pl.levant.payment.PaymentPolicy;

class YamlPolicyLoaderTest {

  private static final String VALID =
      """
      allowedCurrency: GBP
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

  @ParameterizedTest
  @MethodSource("missingRequiredValues")
  void givenMissingRequiredValue_whenLoading_thenRejectsPolicyValues(String yaml) {
    // given
    var loader = new YamlPolicyLoader(() -> new ByteArrayInputStream(yaml.getBytes(UTF_8)));

    // when
    Throwable rejection = catchThrowable(loader::load);

    // then
    assertThat(rejection)
        .isInstanceOf(RejectedPolicy.class)
        .hasMessage("Invalid policy values")
        .hasCauseInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void givenSourceCannotBeOpened_whenLoading_thenPreservesIoFailure() {
    // given
    IOException cause = new IOException("source unavailable");
    var loader =
        new YamlPolicyLoader(
            () -> {
              throw cause;
            });

    // when
    Throwable rejection = catchThrowable(loader::load);

    // then
    assertThat(rejection)
        .isInstanceOf(RejectedPolicy.class)
        .hasMessage("Could not read the configured policy source")
        .hasCause(cause);
  }

  @Test
  void givenMalformedYaml_whenLoading_thenReportsInvalidYaml() {
    // given
    String yaml = "allowedCurrency: [";
    var loader = new YamlPolicyLoader(() -> new ByteArrayInputStream(yaml.getBytes(UTF_8)));

    // when
    Throwable rejection = catchThrowable(loader::load);

    // then
    assertThat(rejection).isInstanceOf(RejectedPolicy.class).hasMessage("Invalid policy YAML");
  }

  static Stream<String> missingRequiredValues() {
    return Stream.of(
        "null\n",
        VALID.replace("allowedCurrency: GBP\n", ""),
        VALID.replace("maxAmountMinor: 10000\n", ""),
        VALID.replace("minVerificationScore: 70\n", ""),
        VALID.replace("evaluationTimeout: 500ms\n", ""));
  }

  static Stream<String> invalidPolicies() {
    return Stream.of(
        VALID + "allowedCurrency: GBP",
        VALID.replace("allowedCurrency: GBP", "allowedCurrency: XXX"),
        VALID.replace("allowedCurrency: GBP\n", ""),
        VALID.replace("allowedCurrency: GBP", "currency: GBP"),
        VALID.replace("maxAmountMinor: 10000", "maxAmountMinor: 10000.25"),
        VALID.replace("minVerificationScore: 70", "minVerificationScore: 101"),
        VALID.replace("evaluationTimeout: 500ms", "evaluationTimeout: 0ms"),
        VALID.replace("evaluationTimeout: 500ms", "evaluationTimeout: 45s"),
        VALID + "typo: false",
        VALID + "---\nallowedCurrency: USD");
  }
}
