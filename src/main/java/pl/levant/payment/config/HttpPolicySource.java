package pl.levant.payment.config;

import static java.util.concurrent.TimeUnit.NANOSECONDS;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

final class HttpPolicySource implements PolicySource, AutoCloseable {

  private static final int MAX_POLICY_BYTES = 16 * 1024;

  private final HttpRequest request;
  private final HttpClient client;
  private final long timeoutNanos;

  HttpPolicySource(URI location, Duration timeout) {
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("payment.policy-fetch-timeout must be positive");
    }
    this.timeoutNanos = timeout.toNanos();
    this.request = HttpRequest.newBuilder(location).GET().build();
    this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  @Override
  public InputStream openStream() throws IOException {
    CompletableFuture<HttpResponse<byte[]>> pending =
        client.sendAsync(
            request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), MAX_POLICY_BYTES));
    try {
      HttpResponse<byte[]> response = pending.get(timeoutNanos, NANOSECONDS);
      if (response.statusCode() != 200) {
        throw new IOException("Policy source returned HTTP " + response.statusCode());
      }
      return new ByteArrayInputStream(response.body());
    } catch (TimeoutException exception) {
      pending.cancel(true);
      throw new IOException("Policy source request timed out", exception);
    } catch (InterruptedException exception) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new IOException("Policy source request was interrupted", exception);
    } catch (ExecutionException exception) {
      throw new IOException("Policy source request failed", exception.getCause());
    }
  }

  @Override
  public void close() {
    client.close();
  }
}
