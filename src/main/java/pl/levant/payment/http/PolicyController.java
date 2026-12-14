package pl.levant.payment.http;

import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import pl.levant.payment.PaymentPolicyStore;
import pl.levant.payment.config.RejectedPolicy;

@RestController
class PolicyController {

  private static final System.Logger LOGGER = System.getLogger(PolicyController.class.getName());

  private final PaymentPolicyStore policies;

  PolicyController(PaymentPolicyStore policies) {
    this.policies = policies;
  }

  @PostMapping("/admin/reload")
  ReloadResponse reload() {
    long version = policies.reload().version();
    LOGGER.log(INFO, "Payment policy activated (version {0})", Long.toString(version));
    return new ReloadResponse(version);
  }

  @ExceptionHandler(RejectedPolicy.class)
  ProblemDetail rejected(RejectedPolicy exception) {
    LOGGER.log(
        WARNING,
        "Payment policy reload rejected (active version {0}). {1}",
        Long.toString(policies.current().version()),
        exception.logReason());
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage());
  }

  record ReloadResponse(long policyVersion) {}
}
