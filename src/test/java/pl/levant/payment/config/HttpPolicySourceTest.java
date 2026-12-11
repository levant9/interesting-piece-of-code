package pl.levant.payment.config;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class HttpPolicySourceTest {

  private HttpServer server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void givenServerStallsAfterHeaders_whenReadingPolicy_thenResponseBodyTimesOut() throws Exception {
    // given
    CountDownLatch partialResponseSent = new CountDownLatch(1);
    CountDownLatch releaseBody = new CountDownLatch(1);
    URI location =
        serve(
            exchange -> {
              try (exchange) {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('a');
                exchange.getResponseBody().flush();
                partialResponseSent.countDown();
                releaseBody.await(8, SECONDS);
              } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException(exception);
              }
            });

    try (HttpPolicySource source = new HttpPolicySource(location, Duration.ofSeconds(2))) {
      // when
      FutureTask<Throwable> read = new FutureTask<>(() -> catchThrowable(source::openStream));
      Thread.ofVirtual().start(read);
      assertThat(partialResponseSent.await(3, SECONDS)).isTrue();
      Throwable failure = read.get(4, SECONDS);

      // then
      assertThat(failure)
          .isInstanceOf(IOException.class)
          .hasMessage("Policy source request timed out")
          .hasCauseInstanceOf(TimeoutException.class);
    } finally {
      releaseBody.countDown();
    }
  }

  @Test
  void givenOversizedResponse_whenReadingPolicy_thenRejectsIt() throws IOException {
    // given
    byte[] body = new byte[16 * 1024 + 1];
    URI location =
        serve(
            exchange -> {
              try (exchange) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
              }
            });

    try (HttpPolicySource source = new HttpPolicySource(location, Duration.ofSeconds(3))) {
      // when
      Throwable failure = catchThrowable(source::openStream);

      // then
      assertThat(failure)
          .isInstanceOf(IOException.class)
          .hasMessage("Policy source request failed");
    }
  }

  private URI serve(HttpHandler handler) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/policy", handler);
    server.start();
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/policy");
  }
}
