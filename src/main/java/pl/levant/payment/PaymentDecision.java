package pl.levant.payment;

public record PaymentDecision(Status status, Reason reason, long policyVersion) {

  public enum Status {
    APPROVE,
    DECLINE,
    REVIEW
  }

  public enum Reason {
    CHECKS_PASSED(Status.APPROVE),
    UNSUPPORTED_CURRENCY(Status.DECLINE),
    AMOUNT_LIMIT_EXCEEDED(Status.DECLINE),
    MERCHANT_BLOCKED(Status.DECLINE),
    VERIFICATION_SCORE_TOO_LOW(Status.DECLINE),
    PROVIDER_UNAVAILABLE(Status.REVIEW),
    EVALUATION_TIMED_OUT(Status.REVIEW);

    private final Status status;

    Reason(Status status) {
      this.status = status;
    }

    PaymentDecision decision(long policyVersion) {
      return new PaymentDecision(status, this, policyVersion);
    }
  }
}
