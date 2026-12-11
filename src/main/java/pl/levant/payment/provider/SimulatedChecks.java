package pl.levant.payment.provider;

import java.io.IOException;
import java.time.Duration;
import pl.levant.payment.PaymentDecisionService.MerchantProvider;
import pl.levant.payment.PaymentDecisionService.ScoreProvider;

public record SimulatedChecks(
    Duration scoreLatency, Duration merchantLatency, boolean failScore, boolean failMerchant)
    implements ScoreProvider, MerchantProvider {

  public SimulatedChecks {
    if (scoreLatency == null
        || merchantLatency == null
        || scoreLatency.isNegative()
        || merchantLatency.isNegative()) {
      throw new IllegalArgumentException("Both simulated provider latencies must be non-negative");
    }
  }

  @Override
  public int lookup(String reference) throws IOException, InterruptedException {
    Thread.sleep(scoreLatency);
    if (failScore) {
      throw new IOException("Simulated verification provider unavailable");
    }
    return reference.startsWith("ABC-") ? 90 : 50;
  }

  @Override
  public boolean isBlocked(String merchantId) throws IOException, InterruptedException {
    Thread.sleep(merchantLatency);
    if (failMerchant) {
      throw new IOException("Simulated merchant provider unavailable");
    }
    return merchantId.startsWith("BLOCKED-");
  }
}
