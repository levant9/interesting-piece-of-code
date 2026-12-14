# Payment Decisions

A Java 25 and Spring Boot service that decides whether a payment attempt can proceed to the next step. It checks the amount locally, then checks the verification score and merchant status in parallel. Each decision carries a reason and the policy version used to make it. This is a take-home exercise with simulated providers, not a production service.

## Where to look

- [DESIGN.md](DESIGN.md) covers decision precedence, concurrency, idempotency, and the assumptions and trade-offs.
- `PaymentDecisionServiceTest` covers the parallel checks and timeout behavior.
- [`PolicyReloadHttpTest`](src/test/java/pl/levant/payment/http/PolicyReloadHttpTest.java) is the concurrency demo. It pauses a payment while the minimum score rises from 70 to 95. With a score of 90, the original request and its same-key retry both return `APPROVE` under policy v1. A fresh key for the same payment returns `DECLINE` under v2. Run it with `.\mvnw.cmd -Dtest=PolicyReloadHttpTest test` on Windows or `./mvnw -Dtest=PolicyReloadHttpTest test` on macOS and Linux.

## Run locally

Use JDK 25 for both `JAVA_HOME` and the terminal's `java`.

```powershell
.\mvnw.cmd clean verify
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar
```

On Unix, run `./mvnw clean verify`. The app binds to `127.0.0.1:8080` by default.

`verify` also runs Spotless (formatting), SpotBugs (fails the build on findings at its default threshold) and JaCoCo (report in `target/site/jacoco/index.html`).

```bash
curl -sS --json '{"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}' \
  http://127.0.0.1:8080/payments/evaluate
```

```json
{"status":"APPROVE","reason":"CHECKS_PASSED","policyVersion":1}
```

`reference` and `merchantId` are up to 64 characters and must match `[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+`, as in `ABC-123` and `SHOP-42`. `amountMinor` is an integer in minor units, so for GBP `4999` is £49.99.

The simulated providers decide by prefix: a reference starting with `ABC-` scores 90 and any other scores 50, and a merchant starting with `BLOCKED-` is blocked. Try these:

| Input | Result |
|-------|--------|
| `OTHER-123` as `reference` | `DECLINE`, low verification score |
| `BLOCKED-42` as `merchantId` | `DECLINE`, merchant blocked |
| `10001` as `amountMinor` | `DECLINE`, over the default £100 limit |

A completed evaluation returns HTTP 200 with `APPROVE`, `DECLINE` or `REVIEW`. An invalid request returns HTTP 400 with a problem detail.

Start with `--payment.simulation.fail-score=true` to simulate an unavailable provider, or `--payment.simulation.score-latency=2s` to exceed the default deadline. Both produce `REVIEW` with different reasons.

## Run the demo

The demo scripts need the built jar, Bash, `curl` and `jq`. On Windows, use Git Bash and install `jq` with `winget install --id jqlang.jq --exact` ([other downloads](https://jqlang.org/download/)). Check that `jq --version` works in a new shell.

From the repository root, choose a scenario.

```bash
./demo/decisions.sh        # approvals, declines and idempotent replay
./demo/provider-failure.sh # unavailable score provider
./demo/timeout.sh          # score provider exceeds the evaluation budget
```

Each script starts one instance on a free loopback port, runs its scenario, and prints the health and metrics URLs and results. The app stays up while the script accepts `run` (repeat), `metrics` (show cumulative metrics) or `stop`. EOF or Ctrl+C also stops it.

## Retry an evaluation

Send the same `Idempotency-Key` and payment data on a retry. Simultaneous retries share one evaluation. A completed retry returns the original decision and policy version, even after a reload. Use a new key to request a fresh evaluation. A request without a key is evaluated independently.

```bash
curl -sS -H 'Idempotency-Key: eligibility-123' \
  --json '{"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}' \
  http://127.0.0.1:8080/payments/evaluate
```

Reusing a retained key with different payment data returns HTTP 409. A new key returns HTTP 503 when the store is full. The JVM-local store holds 1,024 entries by default and keeps each completed decision for ten minutes (`payment.idempotency.max-entries`, `payment.idempotency.retention`). Expiry or a restart allows a fresh evaluation.

## Reload the policy

The app loads the bundled [payment policy](src/main/resources/payment-policy.yaml) at startup:

```yaml
allowedCurrency: GBP
maxAmountMinor: 10000
minVerificationScore: 70
evaluationTimeout: 500ms
```

`allowedCurrency` is the single currency accepted by the policy. The payment request field is named `currency`.

`evaluationTimeout` is in milliseconds when the unit is omitted, so `"5"` means 5 ms. Prefer explicit units such as `500ms` or `2s`.

For a live reload, start the app with an editable copy:

```powershell
New-Item -ItemType Directory -Force config | Out-Null
Copy-Item src/main/resources/payment-policy.yaml config/payment-policy.yaml
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar --payment.policy-location=file:./config/payment-policy.yaml
```

On Unix, use `mkdir -p config && cp src/main/resources/payment-policy.yaml config/`.

Set `minVerificationScore` to `95` in the copy, then reload. The `ABC-123` request from above, which scores 90, now returns `DECLINE`.

```bash
curl -sS -X POST http://127.0.0.1:8080/admin/reload
```

A valid reload returns the new version. Invalid YAML or policy values return HTTP 422 and keep the active policy. Evaluations already in flight keep their captured version.

`payment.policy-location` also accepts an HTTP or HTTPS URL serving the same document. To try it, serve the `config` directory and start the app in another terminal with that URL. The app reads the URL at startup and on each reload. HTTP responses are limited to 16 KiB, and `payment.policy-fetch-timeout` (default `3s`) bounds the whole fetch. A failed fetch during reload returns HTTP 422 and keeps the active policy.

```powershell
python -m http.server 8000 --bind 127.0.0.1 --directory config
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar --payment.policy-location=http://127.0.0.1:8000/payment-policy.yaml
```

The same HTTP strategy fits a local [AWS AppConfig Agent](https://docs.aws.amazon.com/appconfig/latest/userguide/appconfig-agent.html) endpoint, for example `http://127.0.0.1:2772/applications/payments/environments/dev/configurations/eligibility-policy`. The agent refreshes on its own schedule, and a reload activates whatever it currently serves.

## Operate

- Readiness: `GET /actuator/health/readiness`.
- Metrics: `GET /actuator/metrics/payment.decision.duration` (HTTP evaluations, including replays) and `GET /actuator/metrics/payment.provider.duration` (score and merchant calls, tagged `success`, `error` or `interrupted`).
- Reloads log the active version at `INFO` when accepted and at `WARN` when rejected.
