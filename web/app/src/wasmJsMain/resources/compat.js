// Browser check before loading the app (W-16). Kotlin/Wasm needs WasmGC and Wasm exception handling (W-01).
// The canvas of the app also needs WebGL. External file, so it works under the CSP (no inline script). Loads app.js
// only when all three are supported.
(function () {
    "use strict";
    // Theme chosen in the app (MediaPreferences, key kb.theme): the boot screen is painted in it, not in the system's.
    try {
        var theme = window.localStorage.getItem("kb.theme");
        if (theme === "light" || theme === "dark") document.documentElement.setAttribute("data-theme", theme);
    } catch (e) {
        // Blocked storage: the boot screen follows the system.
    }
    // (module (type (struct))) — a GC struct type.
    var gcModule = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 3, 1, 95, 0]);
    // (module (type (func)) (tag (type 0))) — an exception tag.
    var exceptionModule = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 4, 1, 96, 0, 0, 13, 3, 1, 0, 0]);

    function supported() {
        try {
            return typeof WebAssembly === "object" &&
                WebAssembly.validate(gcModule) === true &&
                WebAssembly.validate(exceptionModule) === true;
        } catch (e) {
            return false;
        }
    }

    // The Compose canvas draws with WebGL (Skiko). Without it the app never paints its first frame and the boot
    // screen would stay on "Carregando…" forever (bug e2e-firefox-no-webgl). The test context is released at once.
    function hasWebGl() {
        try {
            var canvas = document.createElement("canvas");
            var gl = canvas.getContext("webgl2") || canvas.getContext("webgl");
            if (!gl) return false;
            var lose = gl.getExtension("WEBGL_lose_context");
            if (lose) lose.loseContext();
            return true;
        } catch (e) {
            return false;
        }
    }

    function showUnsupported(text) {
        var boot = document.getElementById("boot");
        var message = document.getElementById("boot-message");
        if (boot) boot.className = "unsupported";
        if (message) message.textContent = text;
    }

    if (!supported()) {
        showUnsupported("Seu navegador não é compatível. Atualize para a versão mais recente.");
        return;
    }
    if (!hasWebGl()) {
        showUnsupported("Seu navegador não conseguiu ativar os gráficos (WebGL). " +
            "Ative a aceleração por hardware nas configurações ou use outro navegador.");
        return;
    }
    var script = document.createElement("script");
    script.src = "app.js";
    document.body.appendChild(script);
})();
