# Business requirements

Reverse-engineered from the current behavior of the payment decision service. Version 1.

## Purpose

The service tells the business whether a payment may proceed. The answer is **approve**, **decline** or **manual review**.

## Requirements

1. Every answer includes a reason and the version of the rules that produced it.
2. A payment in any currency other than the allowed one (GBP) is declined immediately.
3. A payment over the maximum amount (£100 by default) is declined immediately.
4. Payments that pass these basic checks are then checked for a verification score and for merchant status. Both checks run at the same time.
5. A blocked merchant is declined. This takes priority over a low verification score.
6. A verification score below the minimum (70 by default) is declined.
7. A payment is approved only when the score is sufficient and the merchant is not blocked.
8. If either check is unavailable or fails, the payment goes to manual review. It is never approved or declined by default.
9. Each payment must be answered within a fixed time limit (500 ms by default). If the limit is exceeded, the payment goes to manual review.
10. A failure in one check ends the evaluation at once, without waiting for the other check.
11. A repeated request with the same retry key returns the original answer and the original rule version. It is not evaluated again.
12. Simultaneous requests with the same retry key share one evaluation.
13. Reusing a retry key with different payment details is rejected.
14. A new retry key always triggers a fresh evaluation. A request without a key is always evaluated independently.
15. Operators can change the rules (allowed currency, maximum amount, minimum score, time limit) and apply them on demand without redeploying.
16. Invalid rules are refused with a clear error, and the current rules stay active.
17. A payment already being evaluated finishes under the rules it started with.
18. Malformed or invalid payment details are rejected with a clear error and are not treated as a decline.
19. Operators can see service health, response times, and which check caused a failure.
20. The service only gives an eligibility opinion. Moving money, clearing and settlement are handled by other systems.

## Accepted trade-offs

This is a home task (proof of concept), not a production service.

- Verification and merchant checks are fake, rule-based stand-ins.
- Retry protection is held in memory only. It is lost on restart, is not shared across instances, and holds 1,024 entries for 10 minutes. New keys are refused when it is full.
- Decisions are not stored, so there is no audit trail.
- There is no login or access control, and anyone who can reach the service can reload the rules. It listens on the local machine only.
- Rule version numbers restart at 1 on each start and are not shared across instances.
- Only one currency and one flat amount limit apply to everyone.
- "Manual review" is only a label. There is no work queue or follow-up process.
- It runs as a single instance with no availability or load targets.
- There are no data-protection, fraud or regulatory controls. Real customer data must not be used.
