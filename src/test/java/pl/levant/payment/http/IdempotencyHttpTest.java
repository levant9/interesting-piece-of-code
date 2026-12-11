package pl.levant.payment.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pl.levant.payment.idempotency.IdempotentPaymentEvaluation.KEY_HEADER;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import pl.levant.payment.PaymentDecisionService;
import pl.levant.payment.PaymentPolicyStore;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IdempotencyHttpTest.UnavailableProviderConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class IdempotencyHttpTest {

  @Autowired private MockMvc mvc;
  @Autowired private UnavailableProviderConfiguration providers;

  @Test
  void givenRetainedKey_whenAmountChanges_thenReturnsConflict() throws Exception {
    // given
    String key = "changed-amount";
    String payment =
        """
        {"reference":"ABC-123","amountMinor":%d,"currency":"GBP","merchantId":"SHOP-42"}
        """;
    evaluate(key, payment.formatted(4999)).andExpect(status().isOk());

    // when
    ResultActions conflict = evaluate(key, payment.formatted(5000));

    // then
    conflict.andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 128})
  void givenUnavailableScoreProvider_whenRetryingEquivalentJson_thenReplaysReviewForBoundaryKeys(
      int keyLength, CapturedOutput output) throws Exception {
    // given
    String key = "k".repeat(keyLength);
    String body =
        """
        {"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}
        """;
    String reordered =
        """
        {"merchantId":"SHOP-42","currency":"GBP","reference":"ABC-123","amountMinor":4999}
        """;
    int callsBefore = providers.scoreCalls.get();

    // when
    ResultActions original = evaluate(key, body);
    ResultActions replay = evaluate(key, reordered);

    // then
    original
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REVIEW"))
        .andExpect(jsonPath("$.reason").value("PROVIDER_UNAVAILABLE"))
        .andExpect(jsonPath("$.policyVersion").value(1));
    replay
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    original.andReturn().getResponse().getContentAsString(),
                    JsonCompareMode.STRICT));
    assertThat(providers.scoreCalls).hasValue(callsBefore + 1);
    assertThat(output.getAll())
        .containsOnlyOnce("Payment score provider failed (java.io.IOException)");
  }

  private ResultActions evaluate(String key, String body) throws Exception {
    return mvc.perform(
        post("/payments/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .header(KEY_HEADER, key)
            .content(body));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class UnavailableProviderConfiguration {

    private final AtomicInteger scoreCalls = new AtomicInteger();

    @Bean
    @Primary
    PaymentDecisionService decisionServiceWithUnavailableScore(PaymentPolicyStore policies) {
      return new PaymentDecisionService(
          policies,
          reference -> {
            scoreCalls.incrementAndGet();
            throw new IOException("Score provider unavailable");
          },
          merchantId -> false);
    }
  }
}
