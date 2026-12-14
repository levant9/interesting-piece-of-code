package pl.levant.payment;

import java.time.Duration;
import java.util.Currency;

public final class TestData {

  public static final Currency GBP = Currency.getInstance("GBP");
  public static final PaymentAttempt ATTEMPT = new PaymentAttempt("ABC-123", 4999, GBP, "SHOP-42");
  public static final String PAYMENT_JSON =
      """
      {"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}
      """;

  private TestData() {}

  /** Policy matching the defaults: GBP, up to 10000 minor units, minimum score 70. */
  public static PaymentPolicyStore policies(Duration evaluationTimeout) {
    return new PaymentPolicyStore(() -> new PaymentPolicy(GBP, 10000, 70, evaluationTimeout));
  }
}
