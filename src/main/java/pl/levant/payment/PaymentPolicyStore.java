package pl.levant.payment;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class PaymentPolicyStore {

  private final Supplier<PaymentPolicy> load;
  private final AtomicReference<Snapshot> active;

  public PaymentPolicyStore(Supplier<PaymentPolicy> load) {
    this.load = Objects.requireNonNull(load, "load");
    this.active = new AtomicReference<>(new Snapshot(1, load.get()));
  }

  public Snapshot current() {
    return active.get();
  }

  public synchronized Snapshot reload() {
    PaymentPolicy candidate = load.get();
    Snapshot activated = new Snapshot(Math.incrementExact(active.get().version()), candidate);
    active.set(activated);
    return activated;
  }

  public record Snapshot(long version, PaymentPolicy policy) {

    public Snapshot {
      Objects.requireNonNull(policy, "policy");
    }
  }
}
