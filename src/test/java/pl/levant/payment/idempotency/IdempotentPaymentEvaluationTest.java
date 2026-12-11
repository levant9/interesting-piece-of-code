package pl.levant.payment.idempotency;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static pl.levant.payment.PaymentDecision.Reason.CHECKS_PASSED;
import static pl.levant.payment.PaymentDecision.Status.APPROVE;

import java.time.Duration;
import java.util.Currency;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.PaymentDecisionService;
import pl.levant.payment.PaymentPolicy;
import pl.levant.payment.PaymentPolicyStore;
import pl.levant.payment.idempotency.IdempotencyStore.Reservation;

@Timeout(10)
class IdempotentPaymentEvaluationTest {

  @Test
  void givenFullStoreAndNoKey_whenEvaluatingTwice_thenBothRequestsRunNormally() throws Exception {
    // given
    Currency currency = Currency.getInstance("GBP");
    PaymentAttempt attempt = new PaymentAttempt("ABC-123", 4999, currency, "SHOP-42");
    IdempotencyStore store = new IdempotencyStore(1, Duration.ofMinutes(1));
    store.reserve("in-flight", attempt);
    AtomicInteger providerCalls = new AtomicInteger();
    PaymentPolicyStore policies =
        new PaymentPolicyStore(() -> new PaymentPolicy(currency, 10000, 70, Duration.ofSeconds(4)));
    PaymentDecisionService decisions =
        new PaymentDecisionService(
            policies,
            reference -> {
              providerCalls.incrementAndGet();
              return 90;
            },
            merchantId -> false);
    IdempotentPaymentEvaluation evaluation = new IdempotentPaymentEvaluation(decisions, store);

    // when
    PaymentDecision first = evaluation.evaluate(attempt, null);
    PaymentDecision second = evaluation.evaluate(attempt, null);

    // then
    assertThat(first).isEqualTo(new PaymentDecision(APPROVE, CHECKS_PASSED, 1));
    assertThat(second).isEqualTo(first);
    assertThat(providerCalls).hasValue(2);
  }

  @Test
  void givenWaitingRetry_whenOwnerIsInterrupted_thenSharesFailureAndAllowsFreshEvaluation()
      throws Exception {
    // given
    Currency currency = Currency.getInstance("GBP");
    var attempt = new PaymentAttempt("ABC-123", 4999, currency, "SHOP-42");
    String key = "interrupted-owner";
    CountDownLatch providerStarted = new CountDownLatch(1);
    CountDownLatch releaseProvider = new CountDownLatch(1);
    AtomicInteger providerCalls = new AtomicInteger();
    var policies =
        new PaymentPolicyStore(
            () -> new PaymentPolicy(currency, 10000, 70, Duration.ofSeconds(15)));
    var decisions =
        new PaymentDecisionService(
            policies,
            reference -> {
              if (providerCalls.incrementAndGet() == 1) {
                providerStarted.countDown();
                if (!releaseProvider.await(10, SECONDS)) {
                  throw new IllegalStateException("Test did not release first provider call");
                }
              }
              return 90;
            },
            merchantId -> false);
    var store = new IdempotencyStore(1, Duration.ofMinutes(1));
    var evaluation = new IdempotentPaymentEvaluation(decisions, store);
    FutureTask<PaymentDecision> original =
        new FutureTask<>(() -> evaluation.evaluate(attempt, key));
    Thread owner = Thread.ofVirtual().start(original);

    try {
      assertThat(providerStarted.await(3, SECONDS)).isTrue();
      Reservation waitingReservation = store.reserve(key, attempt);
      assertThat(waitingReservation.owner()).isFalse();
      FutureTask<PaymentDecision> waitingRetry = new FutureTask<>(waitingReservation::await);
      Thread waitingThread = Thread.ofVirtual().start(waitingRetry);

      try {
        // when
        owner.interrupt();
        Throwable ownerFailure = catchThrowable(() -> original.get(3, SECONDS));
        Throwable retryFailure = catchThrowable(() -> waitingRetry.get(3, SECONDS));

        // then
        assertThat(ownerFailure)
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(InterruptedException.class);
        assertThat(retryFailure)
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class)
            .hasRootCause(ownerFailure.getCause());
        assertThat(evaluation.evaluate(attempt, key).status())
            .isEqualTo(PaymentDecision.Status.APPROVE);
        assertThat(providerCalls).hasValue(2);
      } finally {
        waitingThread.interrupt();
      }
    } finally {
      releaseProvider.countDown();
      owner.interrupt();
    }
  }
}
