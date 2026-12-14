package pl.levant.payment.idempotency;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static pl.levant.payment.PaymentDecision.Reason.CHECKS_PASSED;
import static pl.levant.payment.PaymentDecision.Status.APPROVE;
import static pl.levant.payment.TestData.ATTEMPT;
import static pl.levant.payment.TestData.policies;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.PaymentDecisionService;

@Timeout(10)
class IdempotentPaymentEvaluationTest {

  @Test
  void givenFullStoreAndNoKey_whenEvaluatingTwice_thenBothRequestsRunNormally() throws Exception {
    // given
    IdempotencyStore store = new IdempotencyStore(1, Duration.ofMinutes(1));
    store.reserve("in-flight", ATTEMPT);
    AtomicInteger providerCalls = new AtomicInteger();
    PaymentDecisionService decisions =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> {
              providerCalls.incrementAndGet();
              return 90;
            },
            merchantId -> false);
    IdempotentPaymentEvaluation evaluation = new IdempotentPaymentEvaluation(decisions, store);

    // when
    PaymentDecision first = evaluation.evaluate(ATTEMPT, null);
    PaymentDecision second = evaluation.evaluate(ATTEMPT, null);

    // then
    assertThat(first).isEqualTo(new PaymentDecision(APPROVE, CHECKS_PASSED, 1));
    assertThat(second).isEqualTo(first);
    assertThat(providerCalls).hasValue(2);
  }

  @Test
  void givenProviderThrowsAnError_whenRetriedWithSameKey_thenPropagatesErrorAndReevaluates()
      throws InterruptedException {
    // given
    String key = "provider-error";
    AssertionError providerError = new AssertionError("Provider defect");
    AtomicInteger providerCalls = new AtomicInteger();
    PaymentDecisionService decisions =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(4)),
            reference -> {
              if (providerCalls.incrementAndGet() == 1) {
                throw providerError;
              }
              return 90;
            },
            merchantId -> false);
    IdempotentPaymentEvaluation evaluation =
        new IdempotentPaymentEvaluation(decisions, new IdempotencyStore(1, Duration.ofMinutes(1)));

    // when
    Throwable failure = catchThrowable(() -> evaluation.evaluate(ATTEMPT, key));
    PaymentDecision retry = evaluation.evaluate(ATTEMPT, key);

    // then
    assertThat(failure).isSameAs(providerError);
    assertThat(retry).isEqualTo(new PaymentDecision(APPROVE, CHECKS_PASSED, 1));
    assertThat(providerCalls).hasValue(2);
  }

  @Test
  void givenWaitingRetry_whenOwnerIsInterrupted_thenSharesFailureAndAllowsFreshEvaluation()
      throws Exception {
    // given
    String key = "interrupted-owner";
    CountDownLatch providerStarted = new CountDownLatch(1);
    CountDownLatch releaseProvider = new CountDownLatch(1);
    AtomicInteger providerCalls = new AtomicInteger();
    var decisions =
        new PaymentDecisionService(
            policies(Duration.ofSeconds(15)),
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
        new FutureTask<>(() -> evaluation.evaluate(ATTEMPT, key));
    Thread owner = Thread.ofVirtual().start(original);

    try {
      assertThat(providerStarted.await(3, SECONDS)).isTrue();
      FutureTask<PaymentDecision> waitingRetry =
          new FutureTask<>(() -> evaluation.evaluate(ATTEMPT, key));
      Thread waitingThread = Thread.ofVirtual().start(waitingRetry);

      try {
        await()
            .atMost(Duration.ofSeconds(3))
            .until(() -> waitingThread.getState() == Thread.State.WAITING);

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
        assertThat(evaluation.evaluate(ATTEMPT, key).status())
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
