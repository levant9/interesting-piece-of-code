package pl.levant.payment.http;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pl.levant.payment.TestData.PAYMENT_JSON;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "payment.policy-fetch-timeout=2s")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RemotePolicyReloadHttpTest {

  private static final String POLICY =
      """
      allowedCurrency: GBP
      maxAmountMinor: 10000
      minVerificationScore: %d
      evaluationTimeout: 2s
      """;
  private static final AtomicReference<Reply> upstream =
      new AtomicReference<>(new Reply(200, POLICY.formatted(70)));
  private static HttpServer server;

  @DynamicPropertySource
  static void registerPolicyEndpoint(DynamicPropertyRegistry registry) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/policy",
        exchange -> {
          try (exchange) {
            Reply reply = upstream.get();
            byte[] body = reply.body().getBytes(UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
          }
        });
    server.start();
    registry.add(
        "payment.policy-location",
        () ->
            "http://127.0.0.1:" + server.getAddress().getPort() + "/policy?policy-location-marker");
  }

  @AfterAll
  static void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Autowired private MockMvc mvc;

  @Test
  void givenHttpPolicySource_whenReloading_thenOnlyValidResponsesBecomeActive(CapturedOutput output)
      throws Exception {
    // given
    evaluate()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("APPROVE"))
        .andExpect(jsonPath("$.policyVersion").value(1));

    // when
    upstream.set(new Reply(200, POLICY.formatted(95)));
    ResultActions activated = reload();
    upstream.set(new Reply(503, "upstream-body-marker"));
    ResultActions unavailable = reload();
    upstream.set(new Reply(200, "upstream-body-marker".repeat(1024)));
    ResultActions oversized = reload();
    upstream.set(new Reply(200, POLICY.formatted(95) + "unknown-policy-marker: 1\n"));
    ResultActions unknownProperty = reload();
    upstream.set(new Reply(200, POLICY.formatted(95).replace("2s", "invalid-duration-marker")));
    ResultActions invalid = reload();
    ResultActions finalDecision = evaluate();

    // then
    activated.andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value(2));
    unavailable
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.detail").value("Could not read the configured policy source"));
    oversized
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.detail").value("Could not read the configured policy source"));
    unknownProperty
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.detail").value("Invalid policy YAML"));
    invalid
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.detail").value("Invalid policy values"));
    finalDecision
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DECLINE"))
        .andExpect(jsonPath("$.policyVersion").value(2));
    assertThat(output.getAll())
        .containsOnlyOnce("Payment policy activated (version 2)")
        .contains(
            "Payment policy reload rejected (active version 2)",
            "Policy source returned HTTP 503",
            "Policy source response exceeds 16384 bytes",
            "UnrecognizedPropertyException at line")
        .doesNotContain(
            "policy-location-marker",
            "upstream-body-marker",
            "unknown-policy-marker",
            "invalid-duration-marker");
  }

  private ResultActions reload() throws Exception {
    return mvc.perform(post("/admin/reload"));
  }

  private ResultActions evaluate() throws Exception {
    return mvc.perform(
        post("/payments/evaluate").contentType(MediaType.APPLICATION_JSON).content(PAYMENT_JSON));
  }

  private record Reply(int status, String body) {}
}
