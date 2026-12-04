# Bug Verification: `web-e2e` job cancelled by timeout — headless Firefox on Linux without WebGL does not start the app

- **Slug**: e2e-firefox-no-webgl
- **Tested**: 2026-12-03
- **Assessment**: ./assessment.md
- **Fix**: ./fix.md
- **Result**: partial

## Summary

In a local Linux simulation of the `web-e2e` job (Temurin 21 on Ubuntu Noble, `playwright install --with-deps` and the exact command of the new `ci.yml`), the bug no longer reproduces:
- **Firefox with a window under `xvfb-run`:** passes 28 of 28 tests, including the timing tests.
- **Firefox headless (no WebGL):** now fails at once with the cause, instead of waiting 30 s per test.
- **macOS regression:** no failure was caused by the change. All failures in that environment also happen on the original code, or come from the local stack (real quote API instead of the stub).

The result is **partial**, not verified, for two reasons:
- It was **not** run on the GitHub runner, and the Linux suite was a subset, not the full suite.
- A **factual error** was found in the fix: the `ci.yml` comment and `fix.md` claim that `build/test-results/` keeps the XML of each class already finished when the run is stopped. That is false. Gradle generates the XML only when the task ends.

## Checks Performed

| Check | Command / Action | Result | Notes |
|-------|------------------|--------|-------|
| Reproduction (post-fix), product | Python Playwright 1.64.0 probe, Firefox 157 headless on Linux, against the rebuilt stack | pass | `#boot` now shows "Seu navegador não conseguiu ativar os gráficos (WebGL)…" (before: infinite "Carregando…") |
| Reproduction (post-fix), CI fail-fast | Linux container `eclipse-temurin:21-jdk-noble` + `playwright install --with-deps`; `./gradlew :e2e:e2eTest -Pbrowsers=firefox --tests '*RegisterAndLoginE2ETest*'` (headless) | pass | 7 tests fail in **3.4 s in total** with `IllegalStateException: No WebGL in firefox (headless=true)… -PheadedBrowsers=firefox`. Before: ~45 s each |
| Reproduction (post-fix), CI command | same container; `xvfb-run -a ./gradlew :e2e:e2eTest -Pbrowsers=firefox -PheadedBrowsers=firefox` on 6 classes | pass | **28/28** in 408 s: RegisterAndLogin 7/7, SessionPersistence 4/4, AutoRefresh 4/4 (timings, 205 s), Dashboard 4/4, Deposit 3/3, AppShell 6/6. `xvfb-run -a` worked (`xvfb` installed by `--with-deps`) |
| Full CI run on GitHub | `web-e2e` on PR #7 | not-run | Needs a push of the branch. Not done without your authorization |
| New / updated tests | `AppShellE2ETest` (3 browsers, macOS) and the same class in Linux Firefox | pass | `a browser without WebGL gets the pt-BR message…` passes in chromium/firefox/webkit (12/12 parameterized cases of the class + 2 plain cases on macOS) |
| Regression suite (macOS) | `./gradlew :e2e:e2eTest` (295 tests, 3 browsers, headless, 83 min) | fail (pre-existing / environment) | 59 failures, **none** with "No WebGL". Causes: (a) CSP violations from a fallback font `fonts.gstatic.com/…/notosanssymbols` (Axe, SessionPersistence, ResponsiveLayout, ThemeSwitch, Zoom200, LoadTime); (b) timeouts in Purchase/Redemption/QuoteUnavailable/Dashboard: the local `.env` uses the **real** Mercado Bitcoin API, not the `quote-stub` that CI configures; (c) `KeyboardOnlyE2ETest.kt:139`, already failing in CI on chromium/webkit |
| Baseline (original code) | `git worktree` of HEAD, HEAD's `compat.js` served by `route`; ThemeSwitch + Zoom200 + SessionPersistence, then the same with the fix | same category | Baseline: 13 failures, all CSP/`notosanssymbols`, in the 3 browsers. Fix: 16, same category. The count varies from run to run (SessionPersistence on the fixed code: 4 in the full run, 6 in this one): non-deterministic, pre-existing |
| Lint / type-check | `./gradlew :e2e:ktlintCheck :e2e:detekt` (bug-fix stage) and `:e2e:testClasses` | pass | — |
| Workflow lint | `actionlint` (Docker image `rhysd/actionlint`) on the changed `ci.yml` and the HEAD one | pass | exit 0 in both |

## Output Excerpts

```
### A: headless Firefox (before the fix this hung 30 s per test)
exit=1 elapsed=23s
 RegisterAndLoginE2ETest tests="7" failures="7" time="3.413"
   7 IllegalStateException: No WebGL in firefox (headless=true): the Compose canvas cannot paint, … (xvfb-run … -PheadedBrowsers=firefox).
### B: CI command, Firefox with a window under xvfb-run
exit=0 elapsed=408s
 RegisterAndLoginE2ETest tests="7" failures="0"
 SessionPersistenceE2ETest tests="4" failures="0"
 AutoRefreshE2ETest tests="4" failures="0" time="204.72"
 DashboardE2ETest tests="4" failures="0"
 DepositE2ETest tests="3" failures="0"
 AppShellE2ETest tests="6" failures="0"
```

```
macOS full: 295 tests completed, 59 failed   ("No WebGL" msgs: 0)
baseline: ThemeSwitch 7 / Zoom200 3 / SessionPersistence 3 failures, all "CSP violations … notosanssymbols"
fix:      ThemeSwitch 8 / Zoom200 2 / SessionPersistence 6 failures, all "CSP violations … notosanssymbols"
```

## Residual Risks

- **Not executed on the GitHub runner.** The Linux simulation reproduces the job's steps, but on a different machine: CPU, `ubuntu-latest` image, and the full stack built in the job with `quote-stub`.
- **Firefox under llvmpipe was measured on 28 tests, not the full suite.** The full time of the Firefox suite (about 85 tests), added to Chromium and WebKit, against the step's new 70 min limit has not been measured. On macOS the full suite took 83 min, which shows a 3-browser run can come close to the limit. The step `timeout-minutes: 70` would then end it as a *failure*: that is the intended behaviour, but it would not be a green CI.
- **Factual error in the fix (correct with `/speckit-bug-fix`):** the comment added to `ci.yml` ("test-results has the XML of every class already finished, even when the run is stopped midway") and the matching row in `fix.md` are false. During the macOS run, `e2e/build/test-results/e2eTest/` had only `binary/` until the task ended: Gradle generates the JUnit XML at the end. Publishing `test-results/` does no harm, but it does not deliver partial results. For real partial results:
  - give `e2eTest` a Gradle `timeout` below the step's limit, so the task ends and still writes its reports;
  - or split the browsers into matrix jobs.
- **CSP violations from a fallback font (`notosanssymbols` from `fonts.gstatic.com`)**, non-deterministic, in all 3 browsers on macOS. It exists on the original code (baseline). It did not appear in the CI log for chromium/webkit. Open a separate bug.
- The masked chromium/webkit failures from the assessment are still open (`KeyboardOnlyE2ETest.kt:139` reproduces on macOS in all 3 browsers).

## Recommendation

**Hold — not yet closable.**
1. Correct the false comment about `test-results` in `ci.yml` (and in `fix.md`). Optionally add the Gradle `timeout` to `e2eTest`.
2. Push the branch and confirm on PR #7 that `web-e2e`:
   - **finishes** within the limit;
   - shows no "No WebGL" message and no Firefox `TimeoutError` in `open()`;
   - publishes `web-e2e-reports`.
3. Close the bug only once that run finishes. The remaining chromium/webkit failures and the `notosanssymbols` CSP violation belong in their own bugs (`/speckit-bug-assess`).
