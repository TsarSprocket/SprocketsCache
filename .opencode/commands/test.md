---
description: Run all unit tests; Developer fixes failures in the code
agent: developer
---

Run all unit tests of the project and fix failures.

1. Find the right Gradle test tasks: run `./gradlew :cache:tasks --all` (and for the other modules only if they contain tests) and pick the host/JVM unit-test tasks, e.g. `:cache:testAndroidHostTest`,
   `:cache:jvmTest` if present. Do not run instrumented/device tests and do not build or test iOS on Linux/WSL. Prefer one invocation with `--continue` so all failures are reported.
2. If everything passes, report the result (tests run / passed) and stop.
3. If tests fail: for each failure read the test report and the test, review the **implementation** and fix it. Never modify unit tests or anything in `docs/`. If a test appears wrong (contradicts
   `docs/SPEC.md` / `docs/TEST-SPEC.md`) or flaky, do not touch it: report it to me with your reasoning.
   Stage any file you newly create with `git add <path>` (explicit paths only); do not commit.
4. Re-run the tests after the fixes. Repeat at most 3 fix/run cycles, then stop and report what is still failing and why.
