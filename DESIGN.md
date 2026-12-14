# Payment decision design

The service evaluates one payment attempt against one policy version. The payment attempt and policy are typed, immutable values. The workflow is fixed in Java, with allowed currency, amount limit, score threshold and evaluation budget loaded from YAML. This is a take-home exercise; see [Assumptions and trade-offs](#assumptions-and-trade-offs) for what a real deployment would add.

## Decision precedence

1. An unsupported currency or an amount over the policy limit returns `DECLINE` before any provider call.
2. The verification provider and merchant provider run concurrently:
   - A provider exception within the evaluation budget returns `REVIEW` with `PROVIDER_UNAVAILABLE`.
   - Expiry of the common budget returns `REVIEW` with `EVALUATION_TIMED_OUT`.
   - A provider `Error` follows the server error path and releases any reserved idempotency key.
3. When both checks complete within budget, a blocked merchant takes precedence over a low verification score. Passing both checks returns `APPROVE`.

The response describes eligibility. Payment execution, clearing and settlement belong to the caller's payment system.

## Concurrency and policy

Each evaluation captures the active `PaymentPolicyStore.Snapshot` once. The store performs reloads serially and publishes a fully parsed and validated policy via `AtomicReference`. Each successful reload advances the version, including reloads with equivalent values. Versions are local to the JVM and begin at one after startup.

The configured location selects a `PolicySource` strategy at startup. The classpath and file strategy reads a Spring resource. The HTTP strategy fetches a size-limited document within `payment.policy-fetch-timeout`. Both feed the same YAML loader, so validation and version activation apply equally.

Provider calls use Java virtual threads and share a monotonic time budget measured from submission. The completion queue lets a failure end the evaluation without waiting for the other provider. The evaluator requests cancellation directly, but cancellation is best effort and blocking I/O cleanup can delay the response. Real provider adapters must set their own network timeouts, including for clients that ignore interruption.

## Idempotency

An optional `Idempotency-Key` header makes retries safe:

- The key reserves one slot atomically and is compared against the complete typed payment attempt, so JSON field order has no effect.
- The policy version comes from the first evaluation.
- In-flight retries wait on the shared decision outside the store lock.
- Completed decisions, including `REVIEW`, are retained from completion.
- If the owner exits without a decision, the slot is released and waiters receive the failure.
- Expiry removes only completed entries. When the store is full, new keys are rejected (HTTP 503) rather than evicting retained decisions.

## HTTP and operations

An application decision is HTTP 200 and carries `status`, `reason` and `policyVersion`. Malformed or invalid payment input is HTTP 400. Invalid policy candidates on reload return HTTP 422.

Actuator exposes health and bounded-cardinality timing. The decision timer measures HTTP evaluations, including waits and replays. The provider decorator times each provider call, tagged by provider and outcome. A provider failure that determines the decision is logged at `WARN` with the provider and exception type, and policy reloads log their outcome and the active version.

## Assumptions and trade-offs

- **Simulated providers.** The demo providers are deterministic local stubs. A real integration needs bounded provider clients and admission limits for provider traffic.
- **JVM-local state.** Idempotency entries and policy versions live in memory, so a restart resets them and multiple instances would not agree. A multi-instance deployment would need shared idempotency storage and policy coordination.
- **No durable audit.** Decisions are not persisted. Add durable audit storage if required.
- **No authentication.** Anyone who can reach the reload endpoint can activate the configured policy. The default listener is loopback. Deployments beyond loopback need TLS and an authenticated boundary for application and management traffic.
