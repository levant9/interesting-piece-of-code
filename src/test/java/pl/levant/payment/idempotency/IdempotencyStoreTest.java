package pl.levant.payment.idempotency;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pl.levant.payment.PaymentAttempt;
import pl.levant.payment.PaymentDecision;
import pl.levant.payment.idempotency.IdempotencyStore.RejectedRequest;
import pl.levant.payment.idempotency.IdempotencyStore.Rejection;
import pl.levant.payment.idempotency.IdempotencyStore.Reservation;

@Timeout(8)
class IdempotencyStoreTest {

  private static final PaymentAttempt ATTEMPT =
      new PaymentAttempt("ABC-123", 4999, Currency.getInstance("GBP"), "SHOP-42");
  private static final PaymentDecision APPROVAL =
      new PaymentDecision(PaymentDecision.Status.APPROVE, PaymentDecision.Reason.CHECKS_PASSED, 1);

  @Test
  void givenSimultaneousRetries_whenReserving_thenOnlyOneCallerOwnsTheSharedDecision()
      throws Exception {
    // given
    var store = new IdempotencyStore(1, Duration.ofMinutes(1));
    var start = new CyclicBarrier(2);
    FutureTask<Reservation> first = reserveTogether(store, start);
    FutureTask<Reservation> second = reserveTogether(store, start);

    // when
    Thread.ofVirtual().start(first);
    Thread.ofVirtual().start(second);
    List<Reservation> reservations = List.of(first.get(3, SECONDS), second.get(3, SECONDS));

    // then
    List<Reservation> owners = reservations.stream().filter(Reservation::owner).toList();
    assertThat(owners).hasSize(1);
    store.complete(owners.getFirst(), APPROVAL);
    assertThat(reservations.getFirst().await()).isSameAs(APPROVAL);
    assertThat(reservations.getLast().await()).isSameAs(APPROVAL);
  }

  @Test
  void
      givenCapacityOccupiedByAnInFlightOrRetainedKey_whenReserving_thenOnlyExpiredEntriesAreReplaced() {
    // given
    AtomicLong ticker = new AtomicLong(Long.MAX_VALUE - 20);
    var store = new IdempotencyStore(1, Duration.ofNanos(10), ticker::get);
    Reservation original = store.reserve("original", ATTEMPT);

    // when
    ticker.addAndGet(25);
    Throwable beforeCompletion = catchThrowable(() -> store.reserve("new", ATTEMPT));
    store.complete(original, APPROVAL);
    ticker.addAndGet(9);
    Throwable withinRetention = catchThrowable(() -> store.reserve("new", ATTEMPT));
    Reservation replay = store.reserve("original", ATTEMPT);
    ticker.incrementAndGet();
    Reservation replacement = store.reserve("new", ATTEMPT);

    // then
    assertThat(Arrays.asList(beforeCompletion, withinRetention))
        .allSatisfy(
            rejection ->
                assertThat(rejection)
                    .isInstanceOfSatisfying(
                        RejectedRequest.class,
                        value -> assertThat(value.reason()).isEqualTo(Rejection.CAPACITY_REACHED)));
    assertThat(replay.owner()).isFalse();
    assertThat(replacement.owner()).isTrue();
  }

  @Test
  void givenFailedOwner_whenRetrying_thenWaitersReceiveFailureAndKeyCanBeReservedAgain() {
    // given
    var store = new IdempotencyStore(1, Duration.ofMinutes(1));
    Reservation owner = store.reserve("payment-1", ATTEMPT);
    Reservation waiter = store.reserve("payment-1", ATTEMPT);
    var interruption = new InterruptedException("Owning request interrupted");

    // when
    store.fail(owner, interruption);
    Throwable failure = catchThrowable(waiter::await);
    Reservation retry = store.reserve("payment-1", ATTEMPT);

    // then
    assertThat(failure).isInstanceOf(IllegalStateException.class).hasCause(interruption);
    assertThat(retry.owner()).isTrue();
  }

  @Test
  void givenCompletedKey_whenPayloadChanges_thenRejectsBeforeExpiryAndAllowsReuseAtExpiry()
      throws Exception {
    // given
    AtomicLong ticker = new AtomicLong();
    IdempotencyStore store = new IdempotencyStore(1, Duration.ofNanos(10), ticker::get);
    String key = "payment-1";
    PaymentAttempt changed = new PaymentAttempt("ABC-123", 5000, ATTEMPT.currency(), "SHOP-42");
    store.complete(store.reserve(key, ATTEMPT), APPROVAL);

    // when
    ticker.set(9);
    Throwable conflict = catchThrowable(() -> store.reserve(key, changed));
    Reservation replay = store.reserve(key, ATTEMPT);
    ticker.incrementAndGet();
    Reservation replacement = store.reserve(key, changed);

    // then
    assertThat(conflict)
        .isInstanceOfSatisfying(
            RejectedRequest.class,
            rejection -> assertThat(rejection.reason()).isEqualTo(Rejection.KEY_CONFLICT));
    assertThat(replay.owner()).isFalse();
    assertThat(replay.await()).isSameAs(APPROVAL);
    assertThat(replacement.owner()).isTrue();
  }

  private static FutureTask<Reservation> reserveTogether(
      IdempotencyStore store, CyclicBarrier start) {
    return new FutureTask<>(
        () -> {
          start.await(3, SECONDS);
          return store.reserve("payment-1", ATTEMPT);
        });
  }
}
