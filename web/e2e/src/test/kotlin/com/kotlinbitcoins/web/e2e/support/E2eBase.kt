package com.kotlinbitcoins.web.e2e.support

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.options.ScreenshotCaret
import com.microsoft.playwright.options.WaitForSelectorState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance

/**
 * Base of the E2E tests (W-17): one Playwright browser per name of `e2e.browsers`, a fresh context per test with
 * locale pt-BR and the time zone America/New_York (to prove that dates are shown in Brasília, FR-037), and every CSP
 * violation (event or console) failing the test (W-15). Run against `docker compose --profile stub up` with
 * `./gradlew :e2e:e2eTest`.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class E2eBase {
    protected val baseUrl: String = System.getProperty("e2e.baseUrl", "http://localhost:8081").trimEnd('/')
    protected val api = ApiClient()
    private val browserNames =
        System
            .getProperty("e2e.browsers", "chromium,firefox,webkit")
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
    private val headedBrowsers =
        System
            .getProperty("e2e.headedBrowsers", "")
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toSet()
    private lateinit var playwright: Playwright
    private val browsers = mutableMapOf<String, Browser>()

    /** Browsers found without WebGL, with the reason: their tests fail at once instead of waiting for `#boot`. */
    private val withoutWebGl = mutableMapOf<String, String>()

    @BeforeAll
    fun startPlaywright() {
        playwright = Playwright.create()
    }

    @AfterAll
    fun stopPlaywright() {
        browsers.values.forEach(Browser::close)
        playwright.close()
    }

    /** Source of `@MethodSource("browsers")`. */
    fun browsers(): List<String> = browserNames

    protected fun <T> withPage(
        browserName: String,
        viewport: Viewport = Viewports.DESKTOP,
        hasTouch: Boolean = false,
        prepare: (BrowserContext) -> Unit = {},
        block: AppPage.() -> T,
    ): T {
        val context =
            browser(browserName).newContext(
                Browser
                    .NewContextOptions()
                    .setViewportSize(viewport.width, viewport.height)
                    .setDeviceScaleFactor(viewport.deviceScaleFactor)
                    .setHasTouch(hasTouch)
                    .setLocale("pt-BR")
                    .setTimezoneId("America/New_York"),
            )
        return context.use {
            prepare(it)
            val appPage = AppPage(it.newPage(), baseUrl)
            val result = appPage.block()
            assertThat(appPage.cspViolations()).describedAs("CSP violations (W-15)").isEmpty()
            result
        }
    }

    private fun browser(name: String): Browser {
        withoutWebGl[name]?.let { error(it) }
        return browsers.getOrPut(name) {
            val type: BrowserType =
                when (name) {
                    "chromium" -> playwright.chromium()
                    "firefox" -> playwright.firefox()
                    "webkit" -> playwright.webkit()
                    else -> error("Unknown browser '$name'")
                }
            val headless = name !in headedBrowsers
            val browser = type.launch(BrowserType.LaunchOptions().setHeadless(headless))
            if (!hasWebGl(browser)) {
                browser.close()
                val reason =
                    "No WebGL in $name (headless=$headless): the Compose canvas cannot paint, the app would never " +
                        "leave the boot screen. On Linux without a GPU, run it with a window under Xvfb " +
                        "(xvfb-run … -PheadedBrowsers=$name)."
                withoutWebGl[name] = reason
                error(reason)
            }
            browser
        }
    }

    /** Same check as compat.js (W-16), once per browser, on a blank page of its own context. */
    private fun hasWebGl(browser: Browser): Boolean =
        browser.newContext().use { context ->
            context.newPage().evaluate(
                "() => { const c = document.createElement('canvas'); " +
                    "return !!(c.getContext('webgl2') || c.getContext('webgl')); }",
            ) as Boolean
        }
}

/** A page of the app with the CSP collector installed before any script runs. */
class AppPage(
    val page: Page,
    private val baseUrl: String,
) {
    val ui = Ui(page)
    private val consoleCspMessages = mutableListOf<String>()

    init {
        page.addInitScript(
            "window.__cspViolations = [];" +
                "document.addEventListener('securitypolicyviolation', e => " +
                "window.__cspViolations.push(e.violatedDirective + ' ' + e.blockedURI));",
        )
        page.onConsoleMessage { message ->
            val text = message.text()
            if (text.contains("Content Security Policy") || text.contains("Content-Security-Policy")) {
                consoleCspMessages += text
            }
        }
    }

    /** Opens the app at [fragment] (e.g. "#/extrato") and waits until the Wasm app replaced the loading screen. */
    fun open(fragment: String = "") {
        page.navigate("$baseUrl/$fragment")
        waitForApp()
    }

    fun waitForApp() {
        val detached = Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED).setTimeout(APP_START_TIMEOUT_MS)
        page.locator("#boot").waitFor(detached)
    }

    /**
     * A screenshot whose own CSP reports are left out: in WebKit, `page.screenshot` injects a `<style>` into the page
     * (even with `caret: initial`), which the CSP of the app refuses. The reports raised during the capture go away.
     */
    fun screenshotOutsideCsp(): ByteArray {
        val windowCount = (page.evaluate("() => (window.__cspViolations || []).length") as Number).toInt()
        val consoleCount = consoleCspMessages.size
        val png = page.screenshot(Page.ScreenshotOptions().setCaret(ScreenshotCaret.INITIAL))
        page.waitForTimeout(CSP_REPORT_SETTLE_MS)
        page.evaluate("n => { if (window.__cspViolations) window.__cspViolations.length = n; }", windowCount)
        while (consoleCspMessages.size > consoleCount) consoleCspMessages.removeAt(consoleCspMessages.lastIndex)
        return png
    }

    @Suppress("UNCHECKED_CAST")
    fun cspViolations(): List<String> =
        (page.evaluate("() => window.__cspViolations || []") as List<String>) + consoleCspMessages

    private companion object {
        const val APP_START_TIMEOUT_MS = 30_000.0
        const val CSP_REPORT_SETTLE_MS = 100.0
    }
}
