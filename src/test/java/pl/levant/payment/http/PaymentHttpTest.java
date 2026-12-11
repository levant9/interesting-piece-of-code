package pl.levant.payment.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pl.levant.payment.idempotency.IdempotentPaymentEvaluation.KEY_HEADER;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
      "payment.simulation.score-latency=0ms",
      "payment.simulation.merchant-latency=0ms",
      "payment.idempotency.max-entries=1"
    })
@AutoConfigureMockMvc
class PaymentHttpTest {

  private static final String VALID =
      """
      {"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private MeterRegistry meters;

  @Test
  void givenEligiblePayment_whenEvaluating_thenReturnsApprovalAndPolicyVersion() throws Exception {
    // given
    var request = post("/payments/evaluate").contentType(MediaType.APPLICATION_JSON).content(VALID);

    // when
    ResultActions response = mvc.perform(request);

    // then
    response
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("APPROVE"))
        .andExpect(jsonPath("$.reason").value("CHECKS_PASSED"))
        .andExpect(jsonPath("$.policyVersion").value(1));
  }

  @ParameterizedTest
  @MethodSource("invalidRequests")
  void givenInvalidInput_whenEvaluating_thenReturnsProblemDetail(String body) throws Exception {
    // given
    var request = post("/payments/evaluate").contentType(MediaType.APPLICATION_JSON).content(body);

    // when
    ResultActions response = mvc.perform(request);

    // then
    response.andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
  }

  @Test
  void givenSeveralIdempotencyHeaders_whenEvaluating_thenReturnsBadRequest() throws Exception {
    // given
    var request =
        post("/payments/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .header(KEY_HEADER, "first", "second")
            .content(VALID);

    // when
    ResultActions response = mvc.perform(request);

    // then
    response
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("Provide one Idempotency-Key header"));
  }

  @ParameterizedTest
  @MethodSource("invalidKeys")
  void givenInvalidIdempotencyKey_whenEvaluating_thenReturnsBadRequest(String key)
      throws Exception {
    // given
    var request =
        post("/payments/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .header(KEY_HEADER, key)
            .content(VALID);

    // when
    var response = mvc.perform(request);

    // then
    response
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.detail")
                .value("Idempotency-Key must have 1–128 characters from A–Z, a–z, 0–9, ._:-"));
  }

  @Test
  void givenFullStore_whenEvaluating_thenExistingKeyReplaysAndNewKeyGetsUnavailable()
      throws Exception {
    // given
    Timer requests =
        meters.timer("payment.decision.duration", "outcome", "APPROVE", "reason", "CHECKS_PASSED");
    Timer scores =
        meters.timer("payment.provider.duration", "provider", "score", "outcome", "success");
    Timer merchants =
        meters.timer("payment.provider.duration", "provider", "merchant", "outcome", "success");
    long initialRequests = requests.count();
    long initialScores = scores.count();
    long initialMerchants = merchants.count();
    MockHttpServletRequestBuilder original =
        post("/payments/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .header(KEY_HEADER, "retained-key")
            .content(VALID);
    mvc.perform(original).andExpect(status().isOk());

    // when
    ResultActions overflow =
        mvc.perform(
            post("/payments/evaluate")
                .contentType(MediaType.APPLICATION_JSON)
                .header(KEY_HEADER, "new-key")
                .content(VALID));
    ResultActions replay = mvc.perform(original);

    // then
    overflow.andExpect(status().isServiceUnavailable());
    replay.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVE"));
    assertThat(requests.count()).isEqualTo(initialRequests + 2);
    assertThat(scores.count()).isEqualTo(initialScores + 1);
    assertThat(merchants.count()).isEqualTo(initialMerchants + 1);
  }

  @Test
  void givenRecordedDecision_whenReadingActuator_thenHealthAndTimingAreAvailable()
      throws Exception {
    // given
    mvc.perform(post("/payments/evaluate").contentType(MediaType.APPLICATION_JSON).content(VALID))
        .andExpect(status().isOk());

    // when
    ResultActions health = mvc.perform(get("/actuator/health/readiness"));
    ResultActions metric = mvc.perform(get("/actuator/metrics/payment.decision.duration"));

    // then
    health.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    metric
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("payment.decision.duration"));
  }

  static Stream<String> invalidRequests() {
    return Stream.of(
        "{}",
        "[1]",
        "{",
        VALID + "{}",
        VALID.replace("\"ABC-123\"", "123"),
        VALID.replace("\"SHOP-42\"", "true"),
        VALID.replace("4999", "-1"),
        VALID.replace("4999", "4999.25"),
        VALID.replace("4999", "\"4999\""),
        VALID.replace("4999", "4999,\"amountMinor\":5000"),
        VALID.replace("4999", "9223372036854775808"),
        VALID.replace("GBP", "ZZZ"),
        VALID.replace("GBP", "XXX"),
        VALID.replace("\"GBP\"", "123"),
        VALID.replace("\"merchantId\"", "\"merchandId\""));
  }

  static Stream<String> invalidKeys() {
    return Stream.of("", "invalid key", "k".repeat(129));
  }
}
