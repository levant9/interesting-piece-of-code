package pl.levant.payment.idempotency;

import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.PaymentDecisionService;

/** Runs an evaluation once per retained key and typed payment attempt. */
public final class IdempotentPaymentEvaluation {

  public static final String KEY_HEADER = "Idempotency-Key";

  private final PaymentDecisionService decisionService;
  private final IdempotencyStore idempotencyStore;

  public IdempotentPaymentEvaluation(
      PaymentDecisionService decisionService, IdempotencyStore idempotencyStore) {
    this.decisionService = decisionService;
    this.idempotencyStore = idempotencyStore;
  }

  public PaymentDecision evaluate(PaymentAttempt attempt, String key) throws InterruptedException {
    if (key == null) {
      return decisionService.evaluate(attempt);
    }

    var reservation = idempotencyStore.reserve(key, attempt);
    if (!reservation.owner()) {
      return reservation.await();
    }

    try {
      PaymentDecision result = decisionService.evaluate(attempt);
      idempotencyStore.complete(reservation, result);
      return result;
    } catch (InterruptedException | RuntimeException | Error failure) {
      idempotencyStore.completeExceptionally(reservation, failure);
      throw failure;
    }
  }
}
