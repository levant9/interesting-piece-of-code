package pl.levant.payment;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pl.levant.payment.PaymentPolicyStore.Snapshot;

@Timeout(10)
class PaymentPolicyStoreTest {

  @Test
  void givenThreeOverlappingReloads_whenTheyComplete_thenEachPublishesANewVersion()
      throws Exception {
    // given
    Currency currency = Currency.getInstance("GBP");
    Duration evaluationTimeout = Duration.ofSeconds(1);
    PaymentPolicy originalPolicy = new PaymentPolicy(currency, 10000, 70, evaluationTimeout);
    PaymentPolicy firstPolicy = new PaymentPolicy(currency, 10000, 80, evaluationTimeout);
    PaymentPolicy secondPolicy = new PaymentPolicy(currency, 10000, 90, evaluationTimeout);
    PaymentPolicy thirdPolicy = new PaymentPolicy(currency, 10000, 95, evaluationTimeout);
    CountDownLatch firstLoading = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    AtomicInteger loads = new AtomicInteger();
    PaymentPolicyStore store =
        new PaymentPolicyStore(
            () ->
                switch (loads.getAndIncrement()) {
                  case 0 -> originalPolicy;
                  case 1 -> {
                    firstLoading.countDown();
                    waitForRelease(releaseFirst);
                    yield firstPolicy;
                  }
                  case 2 -> secondPolicy;
                  case 3 -> thirdPolicy;
                  default -> throw new AssertionError("Unexpected policy load");
                });
    FutureTask<Snapshot> firstReload = new FutureTask<>(store::reload);
    FutureTask<Snapshot> secondReload = new FutureTask<>(store::reload);
    FutureTask<Snapshot> thirdReload = new FutureTask<>(store::reload);

    try {
      // when
      Thread.ofVirtual().start(firstReload);
      assertThat(firstLoading.await(3, SECONDS)).isTrue();
      Thread secondCaller = Thread.ofVirtual().start(secondReload);
      Thread thirdCaller = Thread.ofVirtual().start(thirdReload);
      await()
          .atMost(Duration.ofSeconds(3))
          .until(
              () ->
                  (secondCaller.getState() == Thread.State.BLOCKED || secondReload.isDone())
                      && (thirdCaller.getState() == Thread.State.BLOCKED || thirdReload.isDone()));
      Snapshot duringReload = store.current();
      releaseFirst.countDown();
      Snapshot first = firstReload.get(3, SECONDS);
      Snapshot second = secondReload.get(3, SECONDS);
      Snapshot third = thirdReload.get(3, SECONDS);

      // then
      assertThat(duringReload).isEqualTo(new Snapshot(1, originalPolicy));
      assertThat(first).isEqualTo(new Snapshot(2, firstPolicy));
      assertThat(List.of(second, third))
          .containsExactlyInAnyOrder(new Snapshot(3, secondPolicy), new Snapshot(4, thirdPolicy));
      assertThat(store.current()).isEqualTo(new Snapshot(4, thirdPolicy));
    } finally {
      releaseFirst.countDown();
      firstReload.cancel(true);
      secondReload.cancel(true);
      thirdReload.cancel(true);
    }
  }

  private static void waitForRelease(CountDownLatch release) {
    try {
      if (!release.await(6, SECONDS)) {
        throw new AssertionError("Test did not release first reload");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new AssertionError("First reload was interrupted", exception);
    }
  }
}
