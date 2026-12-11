package pl.levant.payment.idempotency;

import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.PaymentDecisionService;

/** Runs an evaluation once per retained key and typed payment attempt. */
public final class IdempotentPaymentEvaluation {

  public static final String KEY_HEADER = "Idempotency-Key";

  private final PaymentDecisionService decisions;
  private final IdempotencyStore store;

  public IdempotentPaymentEvaluation(PaymentDecisionService decisions, IdempotencyStore store) {
    this.decisions = decisions;
    this.store = store;
  }

  public PaymentDecision evaluate(PaymentAttempt attempt, String key) throws InterruptedException {
    if (key == null) {
      return decisions.evaluate(attempt);
    }

    var reservation = store.reserve(key, attempt);
    if (!reservation.owner()) {
      return reservation.await();
    }

    try {
      PaymentDecision result = decisions.evaluate(attempt);
      store.complete(reservation, result);
      return result;
    } catch (InterruptedException | RuntimeException | Error failure) {
      store.fail(reservation, failure);
      throw failure;
    }
  }
}
