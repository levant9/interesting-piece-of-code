package pl.levant.payment;

import static java.lang.System.Logger.Level.WARNING;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static pl.levant.payment.PaymentDecision.Reason.AMOUNT_LIMIT_EXCEEDED;
import static pl.levant.payment.PaymentDecision.Reason.CHECKS_PASSED;
import static pl.levant.payment.PaymentDecision.Reason.EVALUATION_TIMED_OUT;
import static pl.levant.payment.PaymentDecision.Reason.MERCHANT_BLOCKED;
import static pl.levant.payment.PaymentDecision.Reason.PROVIDER_UNAVAILABLE;
import static pl.levant.payment.PaymentDecision.Reason.UNSUPPORTED_CURRENCY;
import static pl.levant.payment.PaymentDecision.Reason.VERIFICATION_SCORE_TOO_LOW;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import pl.levant.payment.PaymentDecision.Reason;
import pl.levant.payment.PaymentPolicyStore.Snapshot;

public final class PaymentDecisionService {

  private static final System.Logger LOGGER =
      System.getLogger(PaymentDecisionService.class.getName());

  @FunctionalInterface
  public interface ScoreProvider {

    int lookup(String reference) throws Exception;
  }

  @FunctionalInterface
  public interface MerchantProvider {

    boolean isBlocked(String merchantId) throws Exception;
  }

  private final PaymentPolicyStore policies;
  private final ScoreProvider scores;
  private final MerchantProvider merchants;
  private final Executor providerExecutor;
  private final LongSupplier nanoTime;

  public PaymentDecisionService(
      PaymentPolicyStore policies, ScoreProvider scores, MerchantProvider merchants) {
    this(policies, scores, merchants, Thread::startVirtualThread, System::nanoTime);
  }

  PaymentDecisionService(
      PaymentPolicyStore policies,
      ScoreProvider scores,
      MerchantProvider merchants,
      Executor providerExecutor,
      LongSupplier nanoTime) {
    this.policies = Objects.requireNonNull(policies, "policies");
    this.scores = Objects.requireNonNull(scores, "scores");
    this.merchants = Objects.requireNonNull(merchants, "merchants");
    this.providerExecutor = Objects.requireNonNull(providerExecutor, "providerExecutor");
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
  }

  public PaymentDecision evaluate(PaymentAttempt attempt) throws InterruptedException {
    Snapshot snapshot = policies.current();
    PaymentPolicy policy = snapshot.policy();
    if (!policy.currency().equals(attempt.currency())) {
      return UNSUPPORTED_CURRENCY.decision(snapshot.version());
    }
    if (attempt.amountMinor() > policy.maxAmountMinor()) {
      return AMOUNT_LIMIT_EXCEEDED.decision(snapshot.version());
    }
    return evaluateProviders(attempt, policy).decision(snapshot.version());
  }

  private Reason evaluateProviders(PaymentAttempt attempt, PaymentPolicy policy)
      throws InterruptedException {
    CompletionService<Reason> completed = new ExecutorCompletionService<>(providerExecutor);
    long started = nanoTime.getAsLong();
    long budget = policy.evaluationTimeout().toNanos();
    Future<Reason> score =
        completed.submit(() -> withinBudget(() -> scoreReason(attempt, policy), started, budget));
    try {
      Future<Reason> merchant =
          completed.submit(() -> withinBudget(() -> merchantReason(attempt), started, budget));
      try {
        Reason first = await(completed, started, budget, score);
        Reason second = await(completed, started, budget, score);
        return combinedReason(first, second);
      } finally {
        cancelOutstanding(merchant);
      }
    } catch (TimeoutException exception) {
      return EVALUATION_TIMED_OUT;
    } catch (ExecutionException exception) {
      return PROVIDER_UNAVAILABLE;
    } finally {
      cancelOutstanding(score);
    }
  }

  private Reason scoreReason(PaymentAttempt attempt, PaymentPolicy policy) throws Exception {
    int score = scores.lookup(attempt.reference());
    if (score < 0 || score > 100) {
      throw new IllegalStateException("Verification score outside the permitted range");
    }
    return score < policy.minVerificationScore() ? VERIFICATION_SCORE_TOO_LOW : CHECKS_PASSED;
  }

  private Reason merchantReason(PaymentAttempt attempt) throws Exception {
    return merchants.isBlocked(attempt.merchantId()) ? MERCHANT_BLOCKED : CHECKS_PASSED;
  }

  private static Reason combinedReason(Reason first, Reason second) {
    if (first == MERCHANT_BLOCKED || second == MERCHANT_BLOCKED) {
      return MERCHANT_BLOCKED;
    }
    if (first == VERIFICATION_SCORE_TOO_LOW || second == VERIFICATION_SCORE_TOO_LOW) {
      return VERIFICATION_SCORE_TOO_LOW;
    }
    return CHECKS_PASSED;
  }

  private Reason withinBudget(Callable<Reason> check, long started, long budget) throws Exception {
    Reason reason;
    try {
      reason = check.call();
    } catch (Exception failure) {
      if (nanoTime.getAsLong() - started >= budget) {
        return EVALUATION_TIMED_OUT;
      }
      throw failure;
    }
    return nanoTime.getAsLong() - started >= budget ? EVALUATION_TIMED_OUT : reason;
  }

  private Reason await(
      CompletionService<Reason> completed, long started, long budget, Future<Reason> score)
      throws ExecutionException, InterruptedException, TimeoutException {
    long remaining = budget - (nanoTime.getAsLong() - started);
    Future<Reason> result = completed.poll(Math.max(0, remaining), NANOSECONDS);
    if (result == null) {
      throw new TimeoutException();
    }
    try {
      Reason reason = result.get();
      if (reason == EVALUATION_TIMED_OUT) {
        throw new TimeoutException();
      }
      return reason;
    } catch (ExecutionException exception) {
      LOGGER.log(
          WARNING,
          "Payment {0} provider failed ({1})",
          result == score ? "score" : "merchant",
          exception.getCause().getClass().getName());
      throw exception;
    }
  }

  private static void cancelOutstanding(Future<?> check) {
    if (!check.isDone()) {
      // Interrupting a provider can run blocking I/O cleanup on the interrupting thread.
      Thread.startVirtualThread(() -> check.cancel(true));
    }
  }
}
