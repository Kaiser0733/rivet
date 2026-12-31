package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDiagnosticsRoundTest {
    @Test fun pageProbeParsesDprFrozenResourcesAndShaderDiagnostics() {
        val probe = BrowserPageProbeParser.parse(
            """{"nodes":12,"canvas":true,"canvas_count":1,"hidden":false,"visibility_state":"visible",
               "frame_count":5,"last_frame_ms":1700000000000,"since_last_frame_ms":120,
               "hook_age_ms":5000,"frozen":false,"dpr":1.5,"css_width":800,"css_height":1280,
               "cached_scripts":[{"url":"http://127.0.0.1:45179/controls.js","size":7455}],
               "shader":{"first_error":"ERROR: redefinition of 'vViewPosition'",
                 "errors":["ERROR: redefinition of 'vViewPosition'"],"compile_errors":1,
                 "link_errors":0,"webgl_error_count":3,"context_lost":false}}"""
        )
        assertNotNull(probe)
        probe!!
        assertEquals(12, probe.nodeCount)
        assertTrue(probe.hasCanvas == true)
        assertEquals(1, probe.canvasCount)
        assertFalse(probe.frozenNow())
        assertEquals(1.5, probe.devicePixelRatio!!, 0.0001)
        assertEquals(800, probe.cssWidth)
        assertEquals(1280, probe.cssHeight)
        assertEquals(5, probe.frameCount)
        assertEquals(1700000000000L, probe.lastFrameMs)
        assertEquals(120L, probe.sinceLastFrameMs)
        assertEquals("http://127.0.0.1:45179/controls.js", probe.cachedScripts.single().url)
        assertTrue(probe.staleModuleWarning!!.contains("controls.js"))
        assertEquals("ERROR: redefinition of 'vViewPosition'", probe.shader!!.firstError)
        assertEquals(1, probe.shader!!.compileErrors)
        assertEquals(3, probe.shader!!.webglErrorCount)
    }

    @Test fun hiddenAndStalledPagesAreFrozen() {
        val hidden = BrowserPageProbeParser.parse(
            """{"hidden":true,"visibility_state":"hidden","frozen":true,"frame_count":1,
               "last_frame_ms":100,"since_last_frame_ms":5000}"""
        )!!
        assertTrue(hidden.frozenNow())
        val stalled = BrowserPageProbeParser.parse(
            """{"hidden":false,"visibility_state":"visible","frame_count":1,
               "last_frame_ms":100,"since_last_frame_ms":2500}"""
        )!!
        assertTrue(stalled.frozenNow())
        val stale = BrowserPageProbeParser.parse(
            """{"nodes":1,"canvas":false}"""
        )!!
        assertFalse(stale.frozenNow())
    }

    @Test fun sharedScriptsInstallFrameProbeShaderHooksAndCanvasCapture() {
        assertTrue(BrowserPageScripts.hook.contains("__rivetFrames"))
        assertTrue(BrowserPageScripts.hook.contains("__rivetGl"))
        assertTrue(BrowserPageScripts.hook.contains("compileShader"))
        assertTrue(BrowserPageScripts.probe.contains("shader"))
        assertTrue(BrowserPageScripts.probe.contains("cached_scripts"))
        assertTrue(BrowserPageScripts.canvasCapture.contains("__rivetCanvasCapture"))
        assertTrue(BrowserPageScripts.stepFrames(2).contains("requested:n"))
    }

    @Test fun consoleRulesPromoteWebGlErrorsAndDropFaviconNoise() {
        val message = "WebGL: INVALID_OPERATION: drawElements: texture bound to texture unit 0 is not renderable"
        assertTrue(BrowserConsoleRules.isWebGlError(message))
        assertEquals(BrowserConsoleLevel.Error,
            BrowserConsoleRules.effectiveLevel(BrowserConsoleLevel.Warn, message))
        assertEquals(BrowserConsoleLevel.Warn,
            BrowserConsoleRules.effectiveLevel(BrowserConsoleLevel.Warn, "Slow layout warning"))
        assertTrue(BrowserConsoleRules.isFaviconUrl("http://127.0.0.1:45179/favicon.ico?v=2"))
        assertFalse(BrowserConsoleRules.isFaviconUrl("http://127.0.0.1:45179/missing.js"))
        assertTrue(BrowserConsoleRules.isFaviconNoise(
            "Failed to load resource: the server responded with a status of 404 (Not Found)",
            "http://127.0.0.1:45179/favicon.ico"))
        assertFalse(BrowserConsoleRules.isFaviconNoise("Failed to load resource", "game.js"))
    }

    @Test fun frameStepStateParsesCompletion() {
        assertEquals(2 to true, BrowserFrameStepParser.parse("""{"requested":2,"completed":2,"done":true}"""))
        assertEquals(1 to false, BrowserFrameStepParser.parse("""{"requested":2,"completed":1,"done":false}"""))
    }
}
