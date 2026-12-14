package pl.levant.payment.idempotency;

import pl.levant.payment.idempotency.IdempotencyStore.Rejection;

public final class RejectedRequest extends RuntimeException {

  private final Rejection reason;

  public RejectedRequest(Rejection reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Rejection reason() {
    return reason;
  }
}
