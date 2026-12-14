package pl.levant.payment.http;

import static pl.levant.payment.idempotency.IdempotentPaymentEvaluation.KEY_HEADER;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.idempotency.IdempotencyStore.Rejection;
import pl.levant.payment.idempotency.IdempotentPaymentEvaluation;
import pl.levant.payment.idempotency.RejectedRequest;

@RestController
class PaymentController {

  private final IdempotentPaymentEvaluation paymentEvaluation;
  private final MeterRegistry meters;

  PaymentController(IdempotentPaymentEvaluation paymentEvaluation, MeterRegistry meters) {
    this.paymentEvaluation = paymentEvaluation;
    this.meters = meters;
  }

  @PostMapping("/payments/evaluate")
  PaymentDecision evaluate(@RequestBody PaymentAttempt attempt, @RequestHeader HttpHeaders headers)
      throws InterruptedException {
    return evaluateWithTiming(attempt, idempotencyKey(headers));
  }

  private PaymentDecision evaluateWithTiming(PaymentAttempt attempt, String key)
      throws InterruptedException {
    Timer.Sample sample = Timer.start(meters);
    PaymentDecision decision = paymentEvaluation.evaluate(attempt, key);
    sample.stop(
        meters.timer(
            "payment.decision.duration",
            "outcome",
            decision.status().name(),
            "reason",
            decision.reason().name()));
    return decision;
  }

  private static String idempotencyKey(HttpHeaders headers) {
    List<String> keys = headers.get(KEY_HEADER);
    if (keys == null) {
      return null;
    }
    if (keys.size() != 1) {
      throw new RejectedRequest(Rejection.INVALID_KEY, "Provide one Idempotency-Key header");
    }
    return keys.getFirst();
  }

  @ExceptionHandler(RejectedRequest.class)
  ProblemDetail rejectedIdempotentRequest(RejectedRequest rejection) {
    HttpStatus status =
        switch (rejection.reason()) {
          case INVALID_KEY -> HttpStatus.BAD_REQUEST;
          case KEY_CONFLICT -> HttpStatus.CONFLICT;
          case CAPACITY_REACHED -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    return ProblemDetail.forStatusAndDetail(status, rejection.getMessage());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail invalidRequest() {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.BAD_REQUEST,
        "Provide a reference, a positive integer amountMinor, a currency code and a merchantId.");
  }
}
