# Payment decision design

The service evaluates one payment attempt against one policy version. The payment attempt and policy are typed, immutable values. The workflow is fixed in Java, with currency, amount limit, score threshold and evaluation budget loaded from YAML.

## Decision precedence

1. An unsupported currency or an amount over the policy limit returns `DECLINE` before any provider call.
2. The verification provider and merchant provider run concurrently. A provider failure returns `REVIEW` with `PROVIDER_UNAVAILABLE`. Expiry of the common evaluation budget returns `REVIEW` with `EVALUATION_TIMED_OUT`.
3. When both checks complete within budget, a blocked merchant takes precedence over a low verification score. Passing both checks returns `APPROVE`.

The response describes eligibility. Payment execution, clearing and settlement belong to the caller's payment system.

## Concurrency and policy

Each evaluation captures the active `PaymentPolicyStore.Snapshot` once. The store performs reloads serially and publishes a fully parsed and validated policy via `AtomicReference`. Each successful reload advances the version, including reloads with equivalent values. Versions are local to the JVM and begin at one after startup.

The configured location selects a `PolicySource` strategy at startup. The classpath and file strategy reads a Spring resource. The HTTP strategy fetches a size-limited document within the configured `payment.policy-fetch-timeout`. Both feed the same YAML loader so validation and version activation apply equally to both sources.

Provider calls use Java virtual threads. Both share a monotonic time budget measured from submission. The completion queue lets a failure terminate the evaluation without waiting for the other provider. Outstanding cancellation is best effort and dispatched away from the calling thread, since Java I/O cancellation can block during cleanup. Provider adapters must impose their own network timeouts in a deployment, including when a client ignores interruption.

## HTTP and operations

An application decision is HTTP 200 and carries `status`, `reason` and `policyVersion`. Malformed or invalid payment input is HTTP 400. Anyone who can reach the reload endpoint can activate the configured policy. Invalid policy candidates return HTTP 422. The default listener is loopback, and Actuator exposes health and bounded-cardinality decision timing. Deployments beyond loopback should provide TLS and an authenticated boundary for application and management traffic.

The provider decorator measures the duration of each provider call and tags it with the provider and call outcome. When a provider failure determines the decision, the service logs the provider and exception type at `WARN`. Policy reloads log their outcome and the active version.

An optional idempotency key reserves one slot atomically. The reservation compares the complete typed payment attempt, so JSON field order has no effect and the policy version comes from the first evaluation. In-flight retries wait on the shared decision outside the store lock. Completed decisions, including `REVIEW`, are retained from completion. If the owner exits without a decision, the slot is released and waiters receive the failure. Expiration leaves in-flight entries alone, and capacity pressure preserves retained decisions. The timing metric measures HTTP evaluations, including waits and replays.

The demo providers are deterministic local simulations. There is no distributed policy coordination or durable payment audit. For a multi-instance deployment, those would become explicit data requirements, along with admission limits for provider traffic.

JUnit Jupiter 6 comes from the Spring Boot 4 BOM and supports the Spring integration tests.
