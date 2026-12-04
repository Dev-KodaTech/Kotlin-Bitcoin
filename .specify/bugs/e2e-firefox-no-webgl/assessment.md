# Bug Assessment: job `web-e2e` cancelado por timeout — Firefox headless no Linux sem WebGL não inicia o app

- **Slug**: e2e-firefox-no-webgl
- **Created**: 2026-12-03
- **Source**: pasted text + screenshot of https://github.com/Dev-KodaTech/Kotlin-Bitcoin/actions/runs/47172128006/job/144495734688?pr=7 (host: `github.com`, allowlisted; read with `gh run view --log`, no other page fetched)
- **Verdict**: valid (reproduced locally on Linux)
- **Severity**: high

## Report (verbatim or summarized)

> verifique Error: The operation was canceled.

Screenshot of the `web-e2e` job (PR #7, branch `design/frontend`, commit `16336a7`): "cancelled … in 1h 30m 21s". The `E2E tests` step ran for 1h20m37s and ended with `Error: The operation was canceled.`, after a series of `RedemptionE2ETest` / `RedemptionSubmissionSafetyE2ETest > … > [2] firefox FAILED` entries, all with `com.microsoft.playwright.TimeoutError`.

## Symptom

The `web-e2e` job reaches its `timeout-minutes: 90` and GitHub cancels it ("The operation was canceled."). It never finishes, so it has no result and no reports. The cause is that **almost every Firefox test fails by timeout**: Firefox never gets past the app's loading screen, and each test spends 30 s or more waiting before it fails. Expected: the suite finishes within the limit, with a pass/fail result for each browser.

Evidence from the log of run 47172128006 (4187 lines, read in full with `gh run view --log`):

| Browser | Failures recorded before the cancellation |
|---|---|
| chromium | 2 |
| firefox | **71** |
| webkit | 4 |

- Every Firefox failure is a `TimeoutError` on the line of the test that calls `open(...)` (e.g. `RegisterAndLoginE2ETest.kt:18`, `ThemeSwitchE2ETest.kt:100`, `KeyboardOnlyE2ETest.kt:64`, `SessionExpiryE2ETest.kt:24`), i.e. in `AppPage.waitForApp()`: `#boot` is never removed.
- Each Firefox failure takes about 45–60 s (30 s for `APP_START_TIMEOUT_MS` plus setup). 71 × ~50 s ≈ 60 min, which uses up the job's 90 min (8 min of setup before the step).
- **Long-standing regression**: every CI run since the frontend landed (2026-11-17) is `cancelled` or `failure`. Run 44437099848 (2026-11-19, commit `693eb4e`) shows the same pattern: chromium 3, **firefox 78**, webkit 4. The last green run (`10e3c8d`, 2026-11-11) had no frontend.
- The artifact `web-e2e-reports` is **empty/missing** ("no valid artifacts found"): the cancellation kills Gradle before it writes the reports. `Logs of the stack` (`if: failure()`) is skipped on cancellation. The CI therefore leaves no diagnostic evidence.

## Reproduction

1. Bring the stack up (`docker compose --profile stub up -d --build --wait`), web at `http://localhost:8081`.
2. Open `http://<host>:8081/#/cadastro` in **Firefox 157 headless on Linux** (Playwright 1.64.0 image, `mcr.microsoft.com/playwright/python:v1.64.0-noble`, `--add-host=host.docker.internal:host-gateway`).
3. Wait for `#boot` to be removed (30 s).

Observed result (2026-12-03, probe script in the session scratchpad):

```
== chromium 156.0.8078.4
  boot removed after 0.8s
  webgl: webgl2 ANGLE (… SwiftShader Device (Subzero) …)
  heading found after 0.3s
== firefox 157.0
  boot NOT removed: TimeoutError
  webgl: none
  heading NOT found: TimeoutError
  [warning] Failed to create WebGL context: WebGL creation failed:
            * AllowWebgl2:false restricts context creation on this system.
  [pageerror] Exception while trying to handle coroutine exception
```

Counter-test: the same `RegisterAndLoginE2ETest › registration…` with `-Pbrowsers=firefox` **passes in 11 s on macOS** (Firefox 157 with a real GPU). The failure depends on the environment (Linux without a GPU), not on the code of the screens.

Variations tried on the Linux container, **none of which gave WebGL to headless Firefox**:
- `firefoxUserPrefs {"webgl.force-enabled": true}` → passes the blocklist but fails with `tryNativeGL () / Exhausted GL driver options (FEATURE_FAILURE_WEBGL_EXHAUSTED_DRIVERS)`;
- the same plus `webgl.disabled=false`, `gfx.webrender.software=true` → same error;
- installing Mesa (`libgl1-mesa-dri libegl1 libgl1`), with or without `webgl.force-enabled` → same error.
- **Headed Firefox under Xvfb → works**: `Xvfb :99 &` + `DISPLAY=:99`, `headless=false`, with no extra prefs or packages:

```
== firefox 157.0
  boot removed after 1.9s
  webgl: webgl2 llvmpipe, or similar
  heading found after 0.2s
```

  (In the container, `xvfb-run -a` hung waiting for Xvfb's signal; starting Xvfb by hand works. GitHub's `ubuntu-latest` runners already ship `xvfb`, and `xvfb-run` normally works there.)

## Suspected Code Paths

- `web/app/src/wasmJsMain/kotlin/com/kotlinbitcoins/web/app/main.kt:31-38` — `ComposeViewport` (Skiko) needs a WebGL context to draw. Without it, the coroutine raises an exception ("Exception while trying to handle coroutine exception"), the `LaunchedEffect { withFrameNanos {}; removeBootScreen() }` never runs, and `#boot` stays on screen forever.
- `web/app/src/wasmJsMain/resources/compat.js:1-30` — the compatibility check (W-16) tests only WasmGC + exception handling. **It does not test WebGL**, so a browser without WebGL gets "Carregando…" forever instead of the "unsupported" message.
- `web/e2e/src/test/kotlin/com/kotlinbitcoins/web/e2e/support/E2eBase.kt:74-84` — `browser()` calls `type.launch()` with no options. Headless Firefox on Linux comes up without WebGL. Nothing detects this up front, so each test pays the full timeout.
- `web/e2e/src/test/kotlin/com/kotlinbitcoins/web/e2e/support/E2eBase.kt:112-115,148` — `waitForApp()` with `APP_START_TIMEOUT_MS = 30_000`: the 30 s per test that add up to more than the job's time limit.
- `.github/workflows/ci.yml:78-138` — `timeout-minutes: 90`, `-Pbrowsers` not set (all 3 browsers), `Logs of the stack` with `if: failure()` (does not run on `cancelled`), and no Gradle-level timeout that would let the run end as a *failure* with reports.

## Root Cause Hypothesis

**Confidence: high.** On Linux GitHub runners (no GPU), Playwright's headless Firefox cannot create a WebGL context: the software llvmpipe path is blocked or unavailable. Chromium ships SwiftShader, and WebKit on Linux has its own path. The app is Compose Multiplatform/Wasm (Skiko over WebGL), so it never renders its first frame in Firefox. The boot screen is never removed, and every Firefox test fails in `open()` after 30 s. With about 75 Firefox tests running in series, the suite exceeds `timeout-minutes: 90` and GitHub cancels the job. The cancellation also hides the result: no reports, no stack logs. The few chromium/webkit failures (`KeyboardOnlyE2ETest.kt:139`, `MarketE2ETest.kt:75`, `ResponsiveLayoutE2ETest.kt:39` `DriverException`, `ThemeSwitchE2ETest.kt:30/66/84` `AssertionError` on webkit) are **other problems**. They are masked by the timeout and were not investigated here.

Secondary product issue (same root): a real user without WebGL (hardware acceleration disabled, a GPU on Firefox's blocklist, a VM/RDP without GL) gets an infinite "Carregando…". The project's W-16 requires a clear message for an unsupported browser.

## Proposed Remediation

**Preferred** (unblocks the CI and makes it diagnosable):

1. **Firefox with WebGL in CI** (validated locally on Linux): run Firefox *headed* under Xvfb only in CI. Add a system property `e2e.headless` (default `true`) read in `E2eBase.browser()` → `BrowserType.LaunchOptions().setHeadless(...)`, and in the workflow run `xvfb-run -a ./gradlew :e2e:e2eTest -Pheadless=false`. Fallback, if Xvfb fails on the GitHub runner: remove `firefox` from the CI matrix (`-Pbrowsers=chromium,webkit`) and keep Firefox in the local run (macOS) and in the manual matrix C1/C6/C7 of `checklists/a11y-release.md`. Record that decision in research.md W-17.
2. **Fail fast instead of waiting 30 s × N**: in `E2eBase.browser()`, after launching, open `about:blank` once and check `canvas.getContext('webgl2') || getContext('webgl')`. Without WebGL, throw an error with a clear message (or `Assumptions.abort`) for that browser. This turns 60 min of timeouts into a few seconds and a readable message.
3. **A cancelled CI still leaves evidence**: in `ci.yml`, change `Logs of the stack` to `if: failure() || cancelled()`. Give the `E2E tests` step its own `timeout-minutes` (e.g. 70) below the job's, or set `Test.timeout` in Gradle, so the suite ends with reports before the job is cancelled.

**Product** (same root, can be a separate PR): in `compat.js`, add a WebGL check (`webgl2 || webgl`) next to the WasmGC check, so that a browser without WebGL sees the `unsupported` boot screen with an explanation instead of an infinite "Carregando…". Optionally, catch the startup exception in `main.kt` and show the same message.

**Alternatives**:
- Use the `mcr.microsoft.com/playwright/java` container as the job's runner: it has the same lack of WebGL in headless Firefox (verified with the python image of the same version), so **it does not solve this** on its own.
- Run the 3 browsers in parallel jobs (matrix): shortens the total time and isolates the failures per browser, but Firefox still fails; useful as a complement.
- Only raise `timeout-minutes`: masks the problem and wastes about 1 h of runner per run. **Not recommended.**

**Files likely to change**:
- `.github/workflows/ci.yml`
- `web/e2e/build.gradle.kts` (property `headless`/`e2e.headless`, possibly `Test.timeout`)
- `web/e2e/src/test/kotlin/com/kotlinbitcoins/web/e2e/support/E2eBase.kt`
- `web/app/src/wasmJsMain/resources/compat.js` (product fix)
- `specs/002-frontend-web/research.md` (W-16/W-17: record the WebGL requirement and the CI decision)

**Tests to add or update**:
- E2E: a test (Chromium) that disables WebGL through an init script (`HTMLCanvasElement.prototype.getContext` returning `null` for `webgl*`) and asserts that the boot screen shows the "unsupported" message (W-16) instead of "Carregando…".
- E2E support: the WebGL check in `E2eBase` fails with a message naming the browser and the reason.
- CI: after the fix, a full `web-e2e` run must **finish** (pass or fail) within the limit, with `web-e2e-reports` published.

## Risks & Considerations

- Headed Firefox under Xvfb uses llvmpipe (CPU rendering): it may be slower than Chromium/SwiftShader, which affects `LoadTimeE2ETest` and `AutoRefreshE2ETest` (timings). Measure before trusting the job's time limit.
- Removing Firefox from CI loses automatic coverage of the Firefox-specific shims (`A11yShim.kt`: `focusout` that Firefox does not fire). In that case the manual matrix and a local run on macOS before each release must make up for it.
- After the timeout is removed, the **other chromium/webkit failures** will show up (about 6 tests). Expect the CI to go from "cancelled" to "failure" until they are fixed in their own bugs.
- WebGL check in `compat.js`: creating a WebGL context costs a little at boot, and some browsers count contexts (limit ~16). Release the test context (`WEBGL_lose_context`) after checking.
- Do not touch `.env` (open in the IDE): it is not involved.

## Open Questions

- Resolved: headed Firefox under Xvfb creates WebGL2 (llvmpipe) and starts the app in about 2 s (verified on Linux, Playwright 1.64.0). Still to confirm on the GitHub runner itself, along with the time of the full Firefox suite under llvmpipe.
- [NEEDS CLARIFICATION: is automatic Firefox coverage in CI a requirement (research.md W-17 says "Chromium, Firefox e WebKit"), or is local + manual acceptable?]
- [NEEDS CLARIFICATION: the chromium/webkit failures (`KeyboardOnlyE2ETest.kt:139`, `MarketE2ETest.kt:75`, `ResponsiveLayoutE2ETest.kt:39`, `ThemeSwitchE2ETest.kt` on webkit) — open separate bugs?]
