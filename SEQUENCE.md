# Sequence diagrams

Based on the implementation. See [DESIGN.md](DESIGN.md) for the rationale.

## Evaluate a payment

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as PaymentController
    participant Idem as IdempotentPaymentEvaluation
    participant Keys as IdempotencyStore
    participant Svc as PaymentDecisionService
    participant Pol as PaymentPolicyStore
    participant Score as ScoreProvider
    participant Merch as MerchantProvider

    Client->>API: POST /payments/evaluate (+ optional Idempotency-Key)
    alt malformed body or more than one key header
        API-->>Client: 400 problem detail
    end
    API->>Idem: evaluate(attempt, key)

    alt no Idempotency-Key
        Idem->>Svc: evaluate(attempt)
    else key present
        Idem->>Keys: reserve(key, attempt)
        alt invalid key format
            Keys-->>API: INVALID_KEY
            API-->>Client: 400
        else same key, different payment data
            Keys-->>API: KEY_CONFLICT
            API-->>Client: 409
        else new key and store full
            Keys-->>API: CAPACITY_REACHED
            API-->>Client: 503
        else existing key, same payment (retry)
            Keys-->>Idem: reservation (not owner)
            Note over Idem,Keys: Waits for the owner's decision.<br/>Returns it with the original policy version.
            Idem-->>API: shared decision
            API-->>Client: 200 decision
        else new key (owner)
            Keys-->>Idem: reservation (owner)
            Idem->>Svc: evaluate(attempt)
        end
    end

    Svc->>Pol: current()
    Pol-->>Svc: snapshot (policy + version), captured once

    alt currency not allowed
        Svc-->>Idem: DECLINE UNSUPPORTED_CURRENCY
    else amount over limit
        Svc-->>Idem: DECLINE AMOUNT_LIMIT_EXCEEDED
    else basic checks passed
        par shared time budget (evaluationTimeout)
            Svc->>Score: lookup(reference) on virtual thread
            Score-->>Svc: score or failure
        and
            Svc->>Merch: isBlocked(merchantId) on virtual thread
            Merch-->>Svc: blocked flag or failure
        end
        alt a provider throws within budget
            Svc-->>Idem: REVIEW PROVIDER_UNAVAILABLE
        else budget expires
            Svc-->>Idem: REVIEW EVALUATION_TIMED_OUT
        else both complete
            alt merchant blocked
                Svc-->>Idem: DECLINE MERCHANT_BLOCKED
            else score below minimum
                Svc-->>Idem: DECLINE VERIFICATION_SCORE_TOO_LOW
            else both pass
                Svc-->>Idem: APPROVE CHECKS_PASSED
            end
        end
        Note over Svc,Merch: The remaining provider call is cancelled (best effort)<br/>as soon as the outcome is known.
    end

    opt key present and owner
        Idem->>Keys: complete(reservation, decision)
        Note over Keys: Retained for the retention period, including REVIEW.
    end
    Idem-->>API: decision
    Note over API: Records payment.decision.duration
    API-->>Client: 200 { status, reason, policyVersion }
```

If the owner exits without a decision (interruption, runtime error or `Error`), the key is released and any waiting retries fail.

## Reload the policy

```mermaid
sequenceDiagram
    autonumber
    actor Operator
    participant Admin as PolicyController
    participant Pol as PaymentPolicyStore
    participant Src as PolicySource (file/classpath or HTTP)
    participant Yaml as YamlPolicyLoader
    participant Eval as In-flight evaluations

    Operator->>Admin: POST /admin/reload
    Admin->>Pol: reload() (serialised)
    Pol->>Src: read document (size and time limited for HTTP)
    Src-->>Pol: YAML text
    Pol->>Yaml: parse and validate
    alt invalid or unreachable
        Yaml-->>Admin: RejectedPolicy
        Note over Admin: Logs WARN, keeps active policy
        Admin-->>Operator: 422 problem detail
    else valid
        Pol->>Pol: publish new snapshot, version + 1
        Admin-->>Operator: 200 { policyVersion }
    end
    Note over Eval: Evaluations already running keep the snapshot<br/>they captured. New evaluations use the new version.
```
