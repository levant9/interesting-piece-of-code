package pl.levant.payment.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MeteredPaymentProvidersTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @AfterEach
  void closeMeters() {
    meters.close();
  }

  @Test
  void givenSuccessfulProviders_whenCallingThem_thenDelegatesAndRecordsBothCalls()
      throws Exception {
    // given
    MeteredPaymentProviders providers =
        new MeteredPaymentProviders(String::length, "BLOCKED"::equals, meters);

    // when
    int score = providers.lookup("ABC");
    boolean blocked = providers.isBlocked("BLOCKED");

    // then
    assertThat(score).isEqualTo(3);
    assertThat(blocked).isTrue();
    assertThat(calls("score", "success")).isEqualTo(1);
    assertThat(calls("merchant", "success")).isEqualTo(1);
  }

  @Test
  void givenFailingProviders_whenCallingThem_thenPropagatesFailuresAndRecordsTheirOutcomes() {
    // given
    IOException failed = new IOException("Score service unavailable");
    InterruptedException interrupted = new InterruptedException("Merchant check interrupted");
    MeteredPaymentProviders providers =
        new MeteredPaymentProviders(
            reference -> {
              throw failed;
            },
            merchantId -> {
              throw interrupted;
            },
            meters);

    // when
    Throwable scoreFailure = catchThrowable(() -> providers.lookup("ABC"));
    Throwable merchantFailure = catchThrowable(() -> providers.isBlocked("SHOP"));

    // then
    assertThat(scoreFailure).isSameAs(failed);
    assertThat(merchantFailure).isSameAs(interrupted);
    assertThat(calls("score", "error")).isEqualTo(1);
    assertThat(calls("merchant", "interrupted")).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 101})
  void givenInvalidScore_whenCallingProvider_thenRecordsError(int score) {
    // given
    MeteredPaymentProviders providers =
        new MeteredPaymentProviders(reference -> score, merchantId -> false, meters);

    // when
    Throwable failure = catchThrowable(() -> providers.lookup("ABC"));

    // then
    assertThat(failure).isInstanceOf(IllegalStateException.class);
    assertThat(calls("score", "error")).isEqualTo(1);
    assertThat(
            meters
                .find("payment.provider.duration")
                .tags("provider", "score", "outcome", "success")
                .timer())
        .isNull();
  }

  private long calls(String provider, String outcome) {
    return meters
        .get("payment.provider.duration")
        .tags("provider", provider, "outcome", outcome)
        .timer()
        .count();
  }
}
