# Working on Payment Decisions

- Read `DESIGN.md` before changing behavior. Ask the maintainer before changing a recorded architecture decision.
- Keep the payment domain and evaluation service free of Spring. Bind YAML, HTTP and monitoring in the application adapters.
- Run Maven Wrapper verification on JDK 25 and report actual results. Keep commits and pushes with the maintainer unless asked.
- Name tests `givenCondition_whenAction_thenExpectedOutcome` and mark the phases with `// given`, `// when` and `// then`. Coordinate concurrent tests with latches and bounded waits.
