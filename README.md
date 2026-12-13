# Payment Decisions

A Java 25 and Spring Boot service that decides whether a payment attempt can proceed to the next step. It checks the amount locally, then checks the verification score and merchant status in parallel. Each decision carries a reason and the policy version used to make it.

## Run locally

Use JDK 25 for both `JAVA_HOME` and the terminal's `java`.

```powershell
.\mvnw.cmd clean verify
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar
```

On Unix, run `./mvnw clean verify`. The app binds to `127.0.0.1:8080` by default.

The `verify` phase writes the JaCoCo coverage report to `target/site/jacoco/index.html`. It also checks formatting with Spotless and analyzes production bytecode with SpotBugs. SpotBugs fails the build on findings at its default threshold and writes its XML report to `target/spotbugsXml.xml`.

```bash
curl -sS --json '{"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}' \
  http://127.0.0.1:8080/payments/evaluate
```

```json
{"status":"APPROVE","reason":"CHECKS_PASSED","policyVersion":1}
```

Both `reference` and `merchantId` are limited to 64 characters and must match `[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+`. Use an uppercase ASCII letter followed by uppercase alphanumeric segments separated by hyphens, as in `ABC-123` and `SHOP-42`.

`amountMinor` is an integer in the currency's minor units. For GBP, `4999` is £49.99. Try `OTHER-123` for a low verification score, `BLOCKED-42` for a blocked merchant, or `10001` for an amount over the default £100 limit. A completed evaluation returns HTTP 200 with `APPROVE`, `DECLINE` or `REVIEW`. An invalid request returns HTTP 400 with a problem detail.

Start with `--payment.simulation.fail-score=true` to simulate an unavailable provider or set `--payment.simulation.score-latency=2s` to exceed the default deadline. Both cases produce `REVIEW` with different reasons.

## Run the demo

With JDK 25, Bash, `curl` and `jq` installed, build with `./mvnw clean verify`, then choose a scenario:

```bash
./demo/decisions.sh        # approvals, declines and idempotent replay
./demo/provider-failure.sh # unavailable score provider
./demo/timeout.sh          # score provider exceeds the evaluation budget
```

Each script starts one instance on a loopback port chosen by the OS, runs its scenario, and prints health and metrics URLs and results. The application stays running while the script accepts `run` to repeat the scenario, `metrics` to inspect cumulative metrics, or `stop` to shut it down. EOF or Ctrl+C also stops the instance; metrics reset when it restarts.

## Run the concurrency demo

The [integration test](src/test/java/pl/levant/payment/http/PolicyReloadHttpTest.java) pauses a payment while the minimum score rises from 70 to 95. With a score of 90, the original request and its same-key retry both return `APPROVE` under policy v1. A fresh key for the same payment returns `DECLINE` under v2.

Run the test on Windows with `.\mvnw.cmd -Dtest=PolicyReloadHttpTest test`, or on macOS and Linux with `./mvnw -Dtest=PolicyReloadHttpTest test`.

## Retry an evaluation

Send the same `Idempotency-Key` and payment data on a retry. Simultaneous retries share one evaluation. A completed retry returns the original decision and policy version, even after a reload. Use a new key to request a fresh evaluation. A request without a key is evaluated independently.

```bash
curl -sS -H 'Idempotency-Key: eligibility-123' \
  --json '{"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}' \
  http://127.0.0.1:8080/payments/evaluate
```

Changing the payment data while reusing a retained key returns HTTP 409. A new key returns HTTP 503 when all store slots are occupied. By default the JVM-local store holds up to 1,024 entries and retains each completed decision for ten minutes. Configure these limits with `payment.idempotency.max-entries` and `payment.idempotency.retention`. Expiry or a service restart allows a fresh evaluation.

## Reload the policy

The app loads the bundled [payment policy](src/main/resources/payment-policy.yaml) at startup. For a live reload, use an editable copy.

```powershell
New-Item -ItemType Directory -Force config | Out-Null
Copy-Item src/main/resources/payment-policy.yaml config/payment-policy.yaml
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar --payment.policy-location=file:./config/payment-policy.yaml
```

Change `minVerificationScore` to `95` to make the earlier reference decline after reload.

```bash
curl -sS -X POST http://127.0.0.1:8080/admin/reload
```

A valid reload returns the new version. Invalid YAML or policy values return HTTP 422 and preserve the active snapshot. Evaluations already in flight keep their captured version.

### Load policy over HTTP

`payment.policy-location` also accepts an HTTP or HTTPS URL that serves the same policy document. To try the HTTP strategy locally, serve the editable `config` directory on loopback and launch the app in a separate terminal.

```powershell
python -m http.server 2772 --bind 127.0.0.1 --directory config
```

```powershell
java -jar target/payment-decisions-0.0.1-SNAPSHOT.jar --payment.policy-location=http://127.0.0.1:2772/payment-policy.yaml
```

Edit the file and call the same reload endpoint. The app reads the configured URL on startup and on each reload. Set `payment.policy-fetch-timeout` to override the default `3s` deadline for the full HTTP fetch. HTTP responses are limited to 16 KiB. A failed fetch during reload returns HTTP 422 and preserves the active policy.

To use AWS, deploy the YAML as a freeform configuration and point `payment.policy-location` at the local agent endpoint, for example `http://127.0.0.1:2772/applications/payments/environments/dev/configurations/eligibility-policy`. The agent refreshes its cache on its own schedule. The service activates the currently served policy when an administrator calls reload. [AWS AppConfig Agent](https://docs.aws.amazon.com/appconfig/latest/userguide/appconfig-agent.html)

## Operate and review

- Readiness is available at `GET /actuator/health/readiness`. `GET /actuator/metrics/payment.decision.duration` measures HTTP evaluations, including retained replays. `GET /actuator/metrics/payment.provider.duration` measures actual score and merchant calls with `success`, `error` or `interrupted` outcomes.
- Successful reloads log the activated version at `INFO`. Rejected reloads log the active version at `WARN`.
- Start the code review with `PaymentDecisionServiceTest` for parallel checks and timeout behavior and `PolicyReloadHttpTest` for policy activation during an in-flight evaluation.
- See [DESIGN.md](DESIGN.md) for decision precedence, concurrency and deployment boundaries. This service evaluates payment eligibility. A real integration would use bounded provider clients, durable audit storage when required, and deployment-level TLS and access control.
