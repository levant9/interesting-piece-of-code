package pl.levant.payment.idempotency;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;

/** Shares outstanding evaluations and retains completed decisions within one JVM. */
public final class IdempotencyStore {

  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

  private final int maxEntries;
  private final long retentionNanos;
  private final LongSupplier nanoTime;
  private final Map<String, Entry> entries = new HashMap<>();
  private final Deque<Expiration> expirations = new ArrayDeque<>();

  public IdempotencyStore(int maxEntries, Duration retention) {
    this(maxEntries, retention, System::nanoTime);
  }

  IdempotencyStore(int maxEntries, Duration retention, LongSupplier nanoTime) {
    if (maxEntries < 1) {
      throw new IllegalArgumentException("Idempotency capacity must be positive");
    }
    if (retention == null || retention.isNegative() || retention.isZero()) {
      throw new IllegalArgumentException("Idempotency retention must be positive");
    }
    this.maxEntries = maxEntries;
    this.retentionNanos = retention.toNanos();
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
  }

  synchronized Reservation reserve(String key, PaymentAttempt attempt) {
    validateKey(key);
    evictExpired(nanoTime.getAsLong());
    Entry existing = entries.get(key);
    if (existing != null) {
      return existingReservation(key, attempt, existing);
    }
    if (entries.size() >= maxEntries) {
      throw new RejectedRequest(Rejection.CAPACITY_REACHED, "Idempotency store is full");
    }
    Entry entry = new Entry(attempt, new CompletableFuture<>());
    entries.put(key, entry);
    return new Reservation(key, entry, true);
  }

  private static void validateKey(String key) {
    if (!KEY.matcher(key).matches()) {
      throw new RejectedRequest(
          Rejection.INVALID_KEY,
          "Idempotency-Key must have 1–128 characters from A–Z, a–z, 0–9, ._:-");
    }
  }

  private static Reservation existingReservation(String key, PaymentAttempt attempt, Entry entry) {
    if (!entry.attempt().equals(attempt)) {
      throw new RejectedRequest(
          Rejection.KEY_CONFLICT, "Idempotency-Key is already in use for different payment data");
    }
    return new Reservation(key, entry, false);
  }

  synchronized void complete(Reservation reservation, PaymentDecision result) {
    // Completion order is expiration order because all entries have the same retention period.
    expirations.addLast(new Expiration(reservation.key(), nanoTime.getAsLong() + retentionNanos));
    reservation.entry().result().complete(result);
  }

  synchronized void fail(Reservation reservation, Throwable failure) {
    entries.remove(reservation.key(), reservation.entry());
    reservation.entry().result().completeExceptionally(failure);
  }

  private void evictExpired(long now) {
    Expiration next;
    while ((next = expirations.peekFirst()) != null && next.atNanos() - now <= 0) {
      entries.remove(expirations.removeFirst().key());
    }
  }

  record Reservation(String key, Entry entry, boolean owner) {

    PaymentDecision await() throws InterruptedException {
      try {
        return entry.result().get();
      } catch (ExecutionException exception) {
        throw new IllegalStateException(
            "The shared evaluation did not complete", exception.getCause());
      }
    }
  }

  private record Entry(PaymentAttempt attempt, CompletableFuture<PaymentDecision> result) {}

  private record Expiration(String key, long atNanos) {}

  public enum Rejection {
    INVALID_KEY,
    KEY_CONFLICT,
    CAPACITY_REACHED
  }

  public static final class RejectedRequest extends RuntimeException {

    private final Rejection reason;

    public RejectedRequest(Rejection reason, String message) {
      super(message);
      this.reason = reason;
    }

    public Rejection reason() {
      return reason;
    }
  }
}
