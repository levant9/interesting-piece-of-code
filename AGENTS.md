# Working on Payment Decisions

- Read `DESIGN.md` before changing behavior. Ask the maintainer before changing a decision it describes (precedence, concurrency, idempotency, assumptions).
- Keep the payment domain and evaluation service free of Spring. Bind YAML, HTTP and monitoring in the application adapters.
- Run Maven Wrapper verification on JDK 25 and report actual results. Do not commit or push unless asked.
- Tests:
  - Name them `givenCondition_whenAction_thenExpectedOutcome`.
  - Mark the phases with `// given`, `// when` and `// then`.
  - Coordinate concurrent tests with latches and bounded waits.
