package pl.levant.payment.config;

import static java.util.concurrent.TimeUnit.NANOSECONDS;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.net.http.HttpTimeoutException;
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
        client.sendAsync(request, ignored -> policyBody());
    try {
      HttpResponse<byte[]> response = pending.get(timeoutNanos, NANOSECONDS);
      if (response.statusCode() != 200) {
        throw new ReadFailure("Policy source returned HTTP " + response.statusCode(), null);
      }
      return new ByteArrayInputStream(response.body());
    } catch (TimeoutException exception) {
      pending.cancel(true);
      throw new ReadFailure("Policy source request timed out", exception);
    } catch (InterruptedException exception) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new ReadFailure("Policy source request was interrupted", exception);
    } catch (ExecutionException exception) {
      Throwable failure = exception.getCause();
      if (failure instanceof UncheckedIOException unchecked
          && unchecked.getCause() instanceof ReadFailure readFailure) {
        throw readFailure;
      }
      if (failure instanceof HttpTimeoutException) {
        throw new ReadFailure("Policy source request timed out", failure);
      }
      throw new ReadFailure(
          "Policy source request failed (" + failure.getClass().getSimpleName() + ")", failure);
    }
  }

  private static BodySubscriber<byte[]> policyBody() {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    BodySubscriber<Void> subscriber =
        BodySubscribers.ofByteArrayConsumer(chunk -> chunk.ifPresent(bytes -> append(body, bytes)));
    return BodySubscribers.mapping(subscriber, ignored -> body.toByteArray());
  }

  private static void append(ByteArrayOutputStream body, byte[] bytes) {
    if (bytes.length > MAX_POLICY_BYTES - body.size()) {
      throw new UncheckedIOException(
          new ReadFailure("Policy source response exceeds " + MAX_POLICY_BYTES + " bytes", null));
    }
    body.writeBytes(bytes);
  }

  @Override
  public void close() {
    client.close();
  }
}
