package pl.levant.payment.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pl.levant.payment.TestData.PAYMENT_JSON;
import static pl.levant.payment.idempotency.IdempotentPaymentEvaluation.KEY_HEADER;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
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

  @Autowired private MockMvc mvc;
  @Autowired private MeterRegistry meters;

  @Test
  void givenEligiblePayment_whenEvaluating_thenReturnsApprovalAndPolicyVersion() throws Exception {
    // given
    var request =
        post("/payments/evaluate").contentType(MediaType.APPLICATION_JSON).content(PAYMENT_JSON);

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
            .content(PAYMENT_JSON);

    // when
    ResultActions response = mvc.perform(request);

    // then
    response
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("Provide one Idempotency-Key header"));
  }

  @ParameterizedTest
  @MethodSource("mvcErrors")
  void givenInvalidHttpOperation_whenCallingApi_thenReturnsProblemDetail(
      MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
    // given
    request.accept(MediaType.APPLICATION_JSON);

    // when
    ResultActions response = mvc.perform(request);

    // then
    response
        .andExpect(status().is(expectedStatus))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(expectedStatus));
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
            .content(PAYMENT_JSON);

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
            .content(PAYMENT_JSON);
    mvc.perform(original).andExpect(status().isOk());

    // when
    ResultActions overflow =
        mvc.perform(
            post("/payments/evaluate")
                .contentType(MediaType.APPLICATION_JSON)
                .header(KEY_HEADER, "new-key")
                .content(PAYMENT_JSON));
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
    mvc.perform(
            post("/payments/evaluate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(PAYMENT_JSON))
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
        PAYMENT_JSON + "{}",
        PAYMENT_JSON.replace("\"ABC-123\"", "123"),
        PAYMENT_JSON.replace("\"SHOP-42\"", "true"),
        PAYMENT_JSON.replace("4999", "-1"),
        PAYMENT_JSON.replace("4999", "4999.25"),
        PAYMENT_JSON.replace("4999", "\"4999\""),
        PAYMENT_JSON.replace("4999", "4999,\"amountMinor\":5000"),
        PAYMENT_JSON.replace("4999", "9223372036854775808"),
        PAYMENT_JSON.replace("GBP", "ZZZ"),
        PAYMENT_JSON.replace("GBP", "XXX"),
        PAYMENT_JSON.replace("\"GBP\"", "123"),
        PAYMENT_JSON.replace("\"merchantId\"", "\"merchandId\""));
  }

  static Stream<String> invalidKeys() {
    return Stream.of("", "invalid key", "k".repeat(129));
  }

  static Stream<Arguments> mvcErrors() {
    return Stream.of(
        arguments(get("/unknown-route"), 404),
        arguments(get("/payments/evaluate"), 405),
        arguments(
            post("/payments/evaluate").contentType(MediaType.TEXT_PLAIN).content(PAYMENT_JSON),
            415));
  }
}
