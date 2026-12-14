package pl.levant.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class SimulatedChecksTest {

  @ParameterizedTest
  @MethodSource("invalidLatencies")
  void givenInvalidLatency_whenCreatingChecks_thenRejectsIt(
      Duration scoreLatency, Duration merchantLatency) {
    // given
    // when
    Throwable failure =
        catchThrowable(() -> new SimulatedChecks(scoreLatency, merchantLatency, false, false));

    // then
    assertThat(failure)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Both simulated provider latencies must be non-negative");
  }

  static Stream<Arguments> invalidLatencies() {
    return Stream.of(
        Arguments.of(null, Duration.ZERO),
        Arguments.of(Duration.ZERO, null),
        Arguments.of(Duration.ofMillis(-1), Duration.ZERO),
        Arguments.of(Duration.ZERO, Duration.ofMillis(-1)));
  }

  @ParameterizedTest
  @CsvSource({"ABC-123, 90", "OTHER-123, 50", "ABCDEF-123, 50"})
  void givenReference_whenLookingUpScore_thenUsesExactPrefix(String reference, int expected)
      throws Exception {
    // given
    var checks = new SimulatedChecks(Duration.ZERO, Duration.ZERO, false, false);

    // when
    int score = checks.lookup(reference);

    // then
    assertThat(score).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"BLOCKED-42, true", "SHOP-42, false", "BLOCKEDSHOP-42, false"})
  void givenMerchantId_whenCheckingStatus_thenUsesExactPrefix(String merchantId, boolean expected)
      throws Exception {
    // given
    var checks = new SimulatedChecks(Duration.ZERO, Duration.ZERO, false, false);

    // when
    boolean blocked = checks.isBlocked(merchantId);

    // then
    assertThat(blocked).isEqualTo(expected);
  }

  @Test
  void givenScoreFailureEnabled_whenLookingUpScore_thenThrowsIOException() {
    // given
    var checks = new SimulatedChecks(Duration.ZERO, Duration.ZERO, true, false);

    // when
    Throwable failure = catchThrowable(() -> checks.lookup("ABC-123"));

    // then
    assertThat(failure)
        .isInstanceOf(IOException.class)
        .hasMessage("Simulated verification provider unavailable");
  }

  @Test
  void givenMerchantFailureEnabled_whenCheckingStatus_thenThrowsIOException() {
    // given
    var checks = new SimulatedChecks(Duration.ZERO, Duration.ZERO, false, true);

    // when
    Throwable failure = catchThrowable(() -> checks.isBlocked("SHOP-42"));

    // then
    assertThat(failure)
        .isInstanceOf(IOException.class)
        .hasMessage("Simulated merchant provider unavailable");
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void givenInterruptedThread_whenCallingProvider_thenPropagatesInterruption(boolean score) {
    // given
    var checks = new SimulatedChecks(Duration.ZERO, Duration.ZERO, false, false);
    Thread.currentThread().interrupt();

    // when
    Throwable failure;
    try {
      failure =
          catchThrowable(
              () -> {
                if (score) {
                  checks.lookup("ABC-123");
                } else {
                  checks.isBlocked("SHOP-42");
                }
              });
    } finally {
      Thread.interrupted();
    }

    // then
    assertThat(failure).isInstanceOf(InterruptedException.class);
  }
}
