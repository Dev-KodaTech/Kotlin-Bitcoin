# Bug Fix: `web-e2e` job cancelled by timeout — headless Firefox on Linux without WebGL does not start the app

- **Slug**: e2e-firefox-no-webgl
- **Fixed**: 2026-12-03
- **Assessment**: ./assessment.md
- **Status**: applied (CI validation pending — see Follow-ups)

## Summary

In CI, Firefox now runs with a window under Xvfb (WebGL2 through llvmpipe), while Chromium and WebKit stay headless. If a browser has no WebGL, the E2E base fails each of its tests at once with the cause, instead of waiting 30 s per test. The `web-e2e` job leaves logs and partial results even when it is stopped. In the product, `compat.js` now also checks WebGL and shows a pt-BR message, instead of leaving "Carregando…" on screen forever.

## Changes

| File | Change | Notes |
|------|--------|-------|
| `.github/workflows/ci.yml` | modified | `E2E tests` step: `xvfb-run -a ./gradlew :e2e:e2eTest -PheadedBrowsers=firefox`, `timeout-minutes: 70` (below the job's 90); the artifact also publishes `web/e2e/build/test-results/` (JUnit XML, written only when the task ends — see Correction); `Logs of the stack` with `if: failure() \|\| cancelled()` |
| `web/e2e/build.gradle.kts` | modified | system property `e2e.headedBrowsers` (from `-PheadedBrowsers`, default empty); task description updated |
| `web/e2e/src/test/kotlin/com/kotlinbitcoins/web/e2e/support/E2eBase.kt` | modified | `LaunchOptions().setHeadless(name !in headedBrowsers)`; `hasWebGl()` checked once per browser in a context of its own; without WebGL the browser is closed, the reason is cached and every test of that browser fails at once with `IllegalStateException("No WebGL in … -PheadedBrowsers=…")` |
| `web/e2e/src/test/kotlin/com/kotlinbitcoins/web/e2e/smoke/AppShellE2ETest.kt` | added test | `a browser without WebGL gets the pt-BR message and app js is never requested` (3 browsers) |
| `web/app/src/wasmJsMain/resources/compat.js` | modified | `hasWebGl()` (`webgl2 \|\| webgl`, releases the context with `WEBGL_lose_context`), `showUnsupported(text)` shared with the WasmGC check; ES5 kept (no trailing comma / arrow), because the file must run in old browsers |
| `web/app/src/wasmJsMain/resources/index.html` | modified | comment only: compat.js checks WasmGC, exception handling and WebGL |
| `specs/002-frontend-web/research.md` | modified | W-16: WebGL requirement and message; W-17: Firefox with a window under Xvfb in CI and the E2E fail-fast |

## Diff Highlights (optional)

```kotlin
// E2eBase.browser()
val headless = name !in headedBrowsers
val browser = type.launch(BrowserType.LaunchOptions().setHeadless(headless))
if (!hasWebGl(browser)) {
    browser.close()
    val reason = "No WebGL in $name (headless=$headless): … (xvfb-run … -PheadedBrowsers=$name)."
    withoutWebGl[name] = reason
    error(reason)
}
```

```yaml
- name: E2E tests
  working-directory: web
  timeout-minutes: 70
  run: xvfb-run -a ./gradlew :e2e:e2eTest -PheadedBrowsers=firefox --no-daemon
```

```js
if (!hasWebGl()) {
    showUnsupported("Seu navegador não conseguiu ativar os gráficos (WebGL). " +
        "Ative a aceleração por hardware nas configurações ou use outro navegador.");
    return;
}
```

## Tests Added or Updated

- `AppShellE2ETest › a browser without WebGL gets the pt-BR message and app js is never requested` — with `getContext('webgl*')` returning `null` (init script), `#boot` gets `class="unsupported"`, shows the WebGL message, and `app.js` is never requested. It pins down the product fix (no more infinite "Carregando…").
- The fail-fast in `E2eBase` has no automated test of its own (it is test infrastructure). It is checked by the CI run (see Follow-ups).

## Local Verification

- `./gradlew :e2e:testClasses` → OK.
- `./gradlew :e2e:ktlintCheck :e2e:detekt` → OK (the first run flagged the `description` line over 120 characters in `build.gradle.kts`; fixed).
- `docker compose --profile stub up -d --build --wait web` → `web` image rebuilt with the new `compat.js` (served `compat.js` contains the WebGL check).
- `./gradlew :e2e:e2eTest --tests '*AppShellE2ETest*' --tests '*RegisterAndLoginE2ETest*registration*'` (macOS, chromium/firefox/webkit headless) → **AppShellE2ETest 14/14**, including the new test in the 3 browsers; **RegisterAndLoginE2ETest 3/3** (no regression: WebGL check + `LaunchOptions`).
- Linux (container `mcr.microsoft.com/playwright/python:v1.64.0-noble`, Firefox 157, against the rebuilt stack):
  - headless → `#boot` shows "Seu navegador não conseguiu ativar os gráficos (WebGL)…" (before: infinite "Carregando…");
  - with a window under Xvfb → `webgl2 llvmpipe`, boot removed in 1.1 s, heading "Criar conta" found in 0.4 s.
- Not verified locally: the E2E fail-fast (`E2eBase` without WebGL) running inside Gradle on Linux, and the full suite in CI under Xvfb.

## Deviations from Assessment

- **`-PheadedBrowsers=<list>` instead of a boolean `e2e.headless`**: the assessment proposed `-Pheadless=false` for every browser. Only Firefox was validated with a window under Xvfb. Running Chromium and WebKit with a window too would change an environment that already works (Chromium uses SwiftShader headless) without evidence that it still would. The list lets CI turn on the window for Firefox only.
- **Step `timeout-minutes` instead of Gradle's `Test.timeout`**: the assessment offered both. The step limit is enough to turn a cancellation into a failure (logs and artifact steps then run). Also, the artifact now includes `build/test-results/` (JUnit XML). This is a small widening of `ci.yml`, within the file the assessment listed.
- **The WebGL E2E test runs in the 3 browsers**, not only in Chromium as suggested: it follows the pattern of the WasmGC test next to it and costs about 1 s per browser.
- **`index.html`** (not listed): only the comment that describes what `compat.js` checks was updated.

## Correction (2026-12-03, after `/speckit-bug-test`)

The first version of this report and of the `ci.yml` comment claimed that `build/test-results/` keeps the XML of every class already finished when the run is stopped midway. **That is false**: Gradle writes the JUnit XML and the HTML report only when the `e2eTest` task ends; until then it holds only `binary/` (observed during the macOS run, see `test.md`). The two comments in `ci.yml` were rewritten to say so. A step stopped by its `timeout-minutes` therefore publishes no test report; it still fails (instead of being cancelled) and the stack logs run. For real partial results, a Gradle `timeout` on `e2eTest` below the step's limit would be needed (not done).

## Follow-ups

- Run `web-e2e` on GitHub (PR #7) and confirm that: `xvfb-run` works on `ubuntu-latest` (in the container it hung; on the runner it is expected to work); Firefox under llvmpipe gets through the suite; and the job **finishes** within the limit with `web-e2e-reports` published. Watch the timing tests (`LoadTimeE2ETest`, `AutoRefreshE2ETest`) on Firefox.
- If `xvfb-run` fails on the runner: the fallback from the assessment (`-Pbrowsers=chromium,webkit` in CI, Firefox local + manual matrix C1/C6/C7) — record it in W-17.
- After the timeout is removed, the masked chromium/webkit failures should show up (`KeyboardOnlyE2ETest.kt:139`, `MarketE2ETest.kt:75`, `ResponsiveLayoutE2ETest.kt:39`, `ThemeSwitchE2ETest.kt:30/66/84` on webkit). Open separate bugs (`/speckit-bug-assess`).
- Optional (assessment): catch the startup exception in `main.kt` (a WebGL context lost after `compat.js`) and show the same message.
- Delete the probe image if you no longer need it: `docker rmi mcr.microsoft.com/playwright/python:v1.64.0-noble`.
