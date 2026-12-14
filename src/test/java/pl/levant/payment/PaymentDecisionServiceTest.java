package pl.levant.payment;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static pl.levant.payment.PaymentDecision.Reason.AMOUNT_LIMIT_EXCEEDED;
import static pl.levant.payment.PaymentDecision.Reason.CHECKS_PASSED;
import static pl.levant.payment.PaymentDecision.Reason.EVALUATION_TIMED_OUT;
import static pl.levant.payment.PaymentDecision.Reason.MERCHANT_BLOCKED;
import static pl.levant.payment.PaymentDecision.Reason.PROVIDER_UNAVAILABLE;
import static pl.levant.payment.PaymentDecision.Reason.UNSUPPORTED_CURRENCY;
import static pl.levant.payment.PaymentDecision.Reason.VERIFICATION_SCORE_TOO_LOW;
import static pl.levant.payment.TestData.ATTEMPT;
import static pl.levant.payment.TestData.GBP;
import static pl.levant.payment.TestData.policies;

import java.io.IOException;
import java.time.Duration;
import java.util.Currency;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(10)
class PaymentDecisionServiceTest {

  @Test
  void givenAmountOrCurrencyOutsidePolicy_whenEvaluating_thenDeclinesBeforeCallingProviders()
      throws Exception {
    // given
    AtomicInteger lookups = new AtomicInteger();
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> lookups.incrementAndGet(),
            merchantId -> lookups.incrementAndGet() > 0);
    var overLimit = new PaymentAttempt("ABC-123", 10001, GBP, "SHOP-42");
    var dollars = new PaymentAttempt("ABC-123", 5000, Currency.getInstance("USD"), "SHOP-42");

    // when
    PaymentDecision amountDecision = service.evaluate(overLimit);
    PaymentDecision currencyDecision = service.evaluate(dollars);

    // then
    assertThat(amountDecision).isEqualTo(AMOUNT_LIMIT_EXCEEDED.decision(1));
    assertThat(currencyDecision).isEqualTo(UNSUPPORTED_CURRENCY.decision(1));
    assertThat(lookups).hasValue(0);
  }

  @Test
  void givenTwoIndependentProviders_whenEvaluating_thenBothRunConcurrentlyAndApprove()
      throws Exception {
    // given
    CountDownLatch bothStarted = new CountDownLatch(2);
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> {
              bothStarted.countDown();
              await(bothStarted);
              return 70;
            },
            merchantId -> {
              bothStarted.countDown();
              await(bothStarted);
              return false;
            });
    var atLimit = new PaymentAttempt("ABC-123", 10000, GBP, "SHOP-42");

    // when
    PaymentDecision decision = service.evaluate(atLimit);

    // then
    assertThat(decision).isEqualTo(CHECKS_PASSED.decision(1));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenBlockedMerchantAndLowScore_whenEitherProviderFinishesFirst_thenMerchantBlockWins(
      boolean merchantFirst) throws Exception {
    // given
    LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
    PaymentDecisionService service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(8)),
            reference -> 65,
            merchantId -> true,
            tasks::add,
            System::nanoTime);
    FutureTask<PaymentDecision> evaluation = new FutureTask<>(() -> service.evaluate(ATTEMPT));

    try {
      // when
      Thread.ofVirtual().start(evaluation);
      Runnable score = tasks.poll(3, SECONDS);
      Runnable merchant = tasks.poll(3, SECONDS);
      assertThat(score).isNotNull();
      assertThat(merchant).isNotNull();
      if (merchantFirst) {
        merchant.run();
        score.run();
      } else {
        score.run();
        merchant.run();
      }
      PaymentDecision decision = evaluation.get(3, SECONDS);

      // then
      assertThat(decision).isEqualTo(MERCHANT_BLOCKED.decision(1));
    } finally {
      evaluation.cancel(true);
    }
  }

  @Test
  void givenLowScoreAndEligibleMerchant_whenEvaluating_thenDeclinesForScore() throws Exception {
    // given
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)), reference -> 69, merchantId -> false);

    // when
    PaymentDecision decision = service.evaluate(ATTEMPT);

    // then
    assertThat(decision).isEqualTo(VERIFICATION_SCORE_TOO_LOW.decision(1));
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 101})
  void givenScoreOutsideProviderRange_whenEvaluating_thenReviewsForUnavailableProvider(int score)
      throws Exception {
    // given
    PaymentDecisionService service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)), reference -> score, merchantId -> false);

    // when
    PaymentDecision decision = service.evaluate(ATTEMPT);

    // then
    assertThat(decision).isEqualTo(PROVIDER_UNAVAILABLE.decision(1));
  }

  @Test
  void givenProviderExceptionDuringAnotherCheck_whenEvaluating_thenRequestsCancellationAndReviews()
      throws Exception {
    // given
    CountDownLatch merchantStarted = new CountDownLatch(1);
    CountDownLatch merchantInterrupted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> {
              await(merchantStarted);
              throw new IOException("Provider unavailable");
            },
            merchantId -> {
              merchantStarted.countDown();
              try {
                await(release);
                return true;
              } catch (InterruptedException exception) {
                merchantInterrupted.countDown();
                throw exception;
              }
            });

    try {
      // when
      PaymentDecision decision = service.evaluate(ATTEMPT);

      // then
      assertThat(decision).isEqualTo(PROVIDER_UNAVAILABLE.decision(1));
      assertThat(merchantInterrupted.await(3, SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
  }

  @Test
  void givenMerchantProviderFails_whenEvaluating_thenReviewsAndCancelsScoreCheck()
      throws Exception {
    // given
    CountDownLatch scoreStarted = new CountDownLatch(1);
    CountDownLatch scoreInterrupted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> {
              scoreStarted.countDown();
              try {
                await(release);
                return 90;
              } catch (InterruptedException exception) {
                scoreInterrupted.countDown();
                throw exception;
              }
            },
            merchantId -> {
              await(scoreStarted);
              throw new IOException("Merchant provider unavailable");
            });

    try {
      // when
      PaymentDecision decision = service.evaluate(ATTEMPT);

      // then
      assertThat(decision).isEqualTo(PROVIDER_UNAVAILABLE.decision(1));
      assertThat(scoreInterrupted.await(3, SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {10, 11})
  void givenProviderFailsAtOrAfterDeadline_whenEvaluating_thenReviewsForTimeout(int elapsedSeconds)
      throws Exception {
    // given
    AtomicLong clock = new AtomicLong();
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(10)),
            reference -> {
              clock.set(SECONDS.toNanos(elapsedSeconds));
              throw new IOException("Provider unavailable");
            },
            merchantId -> false,
            Runnable::run,
            clock::get);

    // when
    PaymentDecision decision = service.evaluate(ATTEMPT);

    // then
    assertThat(decision).isEqualTo(EVALUATION_TIMED_OUT.decision(1));
  }

  @Test
  void givenProviderIgnoresInterrupt_whenBudgetExpires_thenReturnsReviewBeforeWorkerExits()
      throws Exception {
    // given
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var service =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(1)),
            reference -> {
              started.countDown();
              try {
                await(release);
              } catch (InterruptedException ignored) {
                interrupted.countDown();
                await(release);
              }
              return 90;
            },
            merchantId -> false);
    FutureTask<PaymentDecision> evaluation = new FutureTask<>(() -> service.evaluate(ATTEMPT));

    try {
      // when
      Thread.ofVirtual().start(evaluation);
      assertThat(started.await(3, SECONDS)).isTrue();
      PaymentDecision decision = evaluation.get(3, SECONDS);

      // then
      assertThat(decision).isEqualTo(EVALUATION_TIMED_OUT.decision(1));
      assertThat(interrupted.await(3, SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
  }

  @Test
  void givenProviderTasksStartAfterTheDeadline_whenEvaluating_thenSkipsBothProviders()
      throws InterruptedException {
    // given
    Duration budget = Duration.ofSeconds(1);
    AtomicLong clock = new AtomicLong();
    AtomicInteger lookups = new AtomicInteger();
    PaymentDecisionService service =
        new PaymentDecisionService(
            policies(budget),
            reference -> lookups.incrementAndGet(),
            merchantId -> lookups.incrementAndGet() > 0,
            task -> {
              clock.set(budget.toNanos() + 1);
              task.run();
            },
            clock::get);

    // when
    PaymentDecision decision = service.evaluate(ATTEMPT);

    // then
    assertThat(decision).isEqualTo(EVALUATION_TIMED_OUT.decision(1));
    assertThat(lookups).hasValue(0);
  }

  @Test
  void givenFirstCheckUsesMostOfBudget_whenSecondStalls_thenWaitsOnlyForRemainingBudget() {
    // given
    Duration budget = Duration.ofSeconds(10);
    AtomicLong clock = new AtomicLong();
    CountDownLatch releaseMerchant = new CountDownLatch(1);
    PaymentDecisionService service =
        new PaymentDecisionService(
            policies(budget),
            reference -> {
              clock.set(budget.minusMillis(250).toNanos());
              return 90;
            },
            merchantId -> {
              await(releaseMerchant);
              return false;
            },
            Thread::startVirtualThread,
            clock::get);

    try {
      // when
      PaymentDecision decision =
          assertTimeoutPreemptively(Duration.ofSeconds(3), () -> service.evaluate(ATTEMPT));

      // then
      assertThat(decision).isEqualTo(EVALUATION_TIMED_OUT.decision(1));
    } finally {
      releaseMerchant.countDown();
    }
  }

  @Test
  void givenTimelyProviders_whenEvaluatorResumesAfterDeadline_thenApproves() throws Exception {
    // given
    AtomicLong clock = new AtomicLong();
    AtomicInteger submissions = new AtomicInteger();
    var service =
        new PaymentDecisionService(
            policies(Duration.ofMillis(100)),
            reference -> 90,
            merchant -> false,
            task -> {
              task.run();
              if (submissions.incrementAndGet() == 2) {
                clock.set(Duration.ofMillis(101).toNanos());
              }
            },
            clock::get);

    // when
    PaymentDecision decision = service.evaluate(ATTEMPT);

    // then
    assertThat(decision).isEqualTo(CHECKS_PASSED.decision(1));
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    if (!latch.await(5, SECONDS)) {
      throw new IllegalStateException("The test did not release this provider");
    }
  }
}
