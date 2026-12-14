package pl.levant.payment.http;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pl.levant.payment.TestData.PAYMENT_JSON;
import static pl.levant.payment.idempotency.IdempotentPaymentEvaluation.KEY_HEADER;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import pl.levant.payment.PaymentDecisionService;
import pl.levant.payment.PaymentPolicyStore;
import pl.levant.payment.idempotency.IdempotentPaymentEvaluation;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PolicyReloadHttpTest.GatedConfiguration.class)
@Timeout(15)
class PolicyReloadHttpTest {

  private static final String ORIGINAL_KEY = "original-evaluation";
  private static final String VALID =
      """
      allowedCurrency: GBP
      maxAmountMinor: 10000
      minVerificationScore: 70
      evaluationTimeout: 8s
      """;
  private static Path policyFile;

  @DynamicPropertySource
  static void loadEditablePolicy(DynamicPropertyRegistry registry) throws IOException {
    policyFile = Files.createTempFile("payment-policy-", ".yaml");
    Files.writeString(policyFile, VALID);
    registry.add("payment.policy-location", () -> policyFile.toUri().toString());
  }

  @AfterAll
  static void removePolicyFile() throws IOException {
    if (policyFile != null) {
      Files.deleteIfExists(policyFile);
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private GatedScore score;
  @MockitoSpyBean private IdempotentPaymentEvaluation evaluation;

  @Test
  void givenInFlightKeyedEvaluation_whenPolicyReloads_thenConcurrentRetrySharesItsDecision()
      throws Exception {
    // given
    FutureTask<MvcResult> outstanding = new FutureTask<>(() -> evaluate(ORIGINAL_KEY).andReturn());
    FutureTask<MvcResult> retry = new FutureTask<>(() -> evaluate(ORIGINAL_KEY).andReturn());
    Thread.ofVirtual().start(outstanding);

    try {
      assertThat(score.started.await(5, SECONDS)).isTrue();

      // when
      Files.writeString(
          policyFile, VALID.replace("minVerificationScore: 70", "minVerificationScore: 95"));
      ResultActions activated = reload();
      Thread retryRequest = Thread.ofVirtual().start(retry);
      await()
          .atMost(Duration.ofSeconds(3))
          .untilAsserted(
              () -> {
                verify(evaluation, times(2)).evaluate(any(), eq(ORIGINAL_KEY));
                assertThat(retryRequest.getState()).isEqualTo(Thread.State.WAITING);
              });
      assertThat(outstanding.isDone()).isFalse();
      assertThat(score.calls).hasValue(1);

      ResultActions newDecision = evaluate("fresh-evaluation");
      score.release.countDown();
      MvcResult oldDecision = outstanding.get(5, SECONDS);
      MvcResult sharedDecision = retry.get(5, SECONDS);

      // then
      activated.andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value(2));
      newDecision
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.policyVersion").value(2))
          .andExpect(jsonPath("$.status").value("DECLINE"))
          .andExpect(jsonPath("$.reason").value("VERIFICATION_SCORE_TOO_LOW"));
      status().isOk().match(oldDecision);
      jsonPath("$.policyVersion").value(1).match(oldDecision);
      jsonPath("$.status").value("APPROVE").match(oldDecision);
      status().isOk().match(sharedDecision);
      jsonPath("$.policyVersion").value(1).match(sharedDecision);
      assertThat(sharedDecision.getResponse().getContentAsString())
          .isEqualTo(oldDecision.getResponse().getContentAsString());
      assertThat(score.calls).hasValue(2);

      System.out.println("Policy reload demo (score 90, threshold raised from 70 to 95)");
      printExchange("Policy reload", activated.andReturn());
      printExchange("Original request (started before reload)", oldDecision);
      printExchange("Same-key retry", sharedDecision);
      printExchange("Fresh key", newDecision.andReturn());
    } finally {
      score.release.countDown();
      outstanding.cancel(true);
      retry.cancel(true);
    }
  }

  private static void printExchange(String label, MvcResult result) throws Exception {
    var request = result.getRequest();
    var response = result.getResponse();
    System.out.printf("%n%s%n> %s %s%n", label, request.getMethod(), request.getRequestURI());
    String key = request.getHeader(KEY_HEADER);
    if (key != null) {
      System.out.println("> " + KEY_HEADER + ": " + key);
    }
    if (request.getContentLength() > 0) {
      System.out.println("> " + request.getContentAsString().strip());
    }
    System.out.printf("< %d %s%n", response.getStatus(), response.getContentAsString());
  }

  private ResultActions reload() throws Exception {
    return mvc.perform(post("/admin/reload"));
  }

  private ResultActions evaluate(String key) throws Exception {
    return mvc.perform(
        post("/payments/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .header(KEY_HEADER, key)
            .content(PAYMENT_JSON));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class GatedConfiguration {

    @Bean
    GatedScore gatedScore() {
      return new GatedScore();
    }

    @Bean
    @Primary
    PaymentDecisionService gatedDecisionService(PaymentPolicyStore policies, GatedScore score) {
      return new PaymentDecisionService(policies, score::lookup, merchantId -> false);
    }
  }

  static final class GatedScore {

    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    int lookup(String reference) throws InterruptedException {
      if (calls.getAndIncrement() == 0) {
        started.countDown();
        if (!release.await(7, SECONDS)) {
          throw new IllegalStateException("Test did not release first provider call");
        }
      }
      return 90;
    }
  }
}
