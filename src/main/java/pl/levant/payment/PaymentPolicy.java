package pl.levant.payment;

import java.time.Duration;
import java.util.Currency;

public record PaymentPolicy(
    Currency currency, long maxAmountMinor, int minVerificationScore, Duration evaluationTimeout) {

  public PaymentPolicy {
    if (currency == null || currency.getDefaultFractionDigits() < 0) {
      throw new IllegalArgumentException("currency must have a defined minor unit");
    }
    if (maxAmountMinor <= 0) {
      throw new IllegalArgumentException("maxAmountMinor must be positive");
    }
    if (minVerificationScore < 0 || minVerificationScore > 100) {
      throw new IllegalArgumentException("minVerificationScore must be between 0 and 100");
    }
    if (evaluationTimeout == null
        || evaluationTimeout.isZero()
        || evaluationTimeout.isNegative()
        || evaluationTimeout.compareTo(Duration.ofSeconds(30)) > 0) {
      throw new IllegalArgumentException(
          "evaluationTimeout must be positive and at most 30 seconds");
    }
  }
}
