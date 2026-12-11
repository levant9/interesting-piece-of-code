package pl.levant.payment.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.Callable;
import pl.levant.payment.PaymentDecisionService.MerchantProvider;
import pl.levant.payment.PaymentDecisionService.ScoreProvider;

final class MeteredPaymentProviders implements ScoreProvider, MerchantProvider {

  private final ScoreProvider scores;
  private final MerchantProvider merchants;
  private final MeterRegistry meters;

  MeteredPaymentProviders(ScoreProvider scores, MerchantProvider merchants, MeterRegistry meters) {
    this.scores = scores;
    this.merchants = merchants;
    this.meters = meters;
  }

  @Override
  public int lookup(String reference) throws Exception {
    return measure("score", () -> scores.lookup(reference));
  }

  @Override
  public boolean isBlocked(String merchantId) throws Exception {
    return measure("merchant", () -> merchants.isBlocked(merchantId));
  }

  private <T> T measure(String provider, Callable<T> operation) throws Exception {
    Timer.Sample sample = Timer.start(meters);
    String outcome = "error";
    try {
      T result = operation.call();
      outcome = "success";
      return result;
    } catch (InterruptedException exception) {
      outcome = "interrupted";
      throw exception;
    } finally {
      sample.stop(
          meters.timer("payment.provider.duration", "provider", provider, "outcome", outcome));
    }
  }
}
