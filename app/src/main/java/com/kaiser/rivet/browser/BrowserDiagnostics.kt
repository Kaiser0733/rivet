package com.kaiser.rivet.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

data class BrowserShaderDiagnostics(
    val firstError: String? = null,
    val errors: List<String> = emptyList(),
    val compileErrors: Int = 0,
    val linkErrors: Int = 0,
    val webglErrorCount: Int = 0,
    val contextLost: Boolean = false,
)

/** Shader/WebGL diagnostics are pinned to the first failure and reset per document. */
internal class BrowserShaderTracker {
    private val errors = ArrayDeque<String>()
    private var first: String? = null
    private var compile = 0
    private var link = 0
    private var webgl = 0
    private var contextLost = false

    @Synchronized
    fun reset() {
        errors.clear()
        first = null
        compile = 0
        link = 0
        webgl = 0
        contextLost = false
    }

    @Synchronized
    fun noteConsole(message: String) {
        val text = message.trim().take(512)
        if (text.isEmpty()) return
        val lower = text.lowercase(Locale.ROOT)
        if (first == null) first = text
        if (errors.size < MAX_ERRORS && text !in errors) errors.addLast(text)
        if ("compile" in lower) compile++
        if ("link" in lower) link++
    }

    @Synchronized
    fun update(probe: BrowserShaderDiagnostics) {
        val pinned = probe.firstError?.trim()?.take(512)?.takeIf { it.isNotEmpty() }
        if (first == null && pinned != null) first = pinned
        for (error in probe.errors) {
            val text = error.trim().take(512)
            if (text.isNotEmpty() && errors.size < MAX_ERRORS && text !in errors) errors.addLast(text)
        }
        compile = maxOf(compile, probe.compileErrors)
        link = maxOf(link, probe.linkErrors)
        webgl = maxOf(webgl, probe.webglErrorCount)
        contextLost = contextLost || probe.contextLost
    }

    @Synchronized
    fun snapshot(): BrowserShaderDiagnostics = BrowserShaderDiagnostics(
        firstError = first,
        errors = errors.toList(),
        compileErrors = compile,
        linkErrors = link,
        webglErrorCount = webgl,
        contextLost = contextLost,
    )

    private companion object {
        const val MAX_ERRORS = 8
    }
}

internal object BrowserConsoleRules {
    private val faviconNames = setOf(
        "favicon.ico", "favicon.png", "favicon.svg",
        "apple-touch-icon.png", "apple-touch-icon-precomposed.png",
    )

    fun isFaviconUrl(raw: String): Boolean {
        val path = raw.substringBefore('#').substringBefore('?')
        val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
        if (name in faviconNames) return true
        return name.startsWith("favicon-") &&
            (name.endsWith(".ico") || name.endsWith(".png") || name.endsWith(".svg"))
    }

    fun isFaviconNoise(message: String, source: String): Boolean {
        if (isFaviconUrl(source)) return true
        if (!message.contains("favicon", ignoreCase = true)) return false
        return message.contains("404", ignoreCase = true) ||
            message.contains("failed to load resource", ignoreCase = true) ||
            message.contains("ERR_", ignoreCase = true)
    }

    fun isWebGlError(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        val webgl = "webgl" in lower || "shader" in lower || "gl_invalid_" in lower ||
            "invalid_operation" in lower || "invalid_framebuffer_operation" in lower ||
            "program link" in lower || "linkprogram" in lower
        if (!webgl) return false
        return "error" in lower || "fail" in lower || "invalid" in lower ||
            "redefinition" in lower || "lost" in lower || "cannot" in lower ||
            "compile" in lower || "link" in lower
    }

    fun effectiveLevel(level: BrowserConsoleLevel, message: String): BrowserConsoleLevel =
        if (level != BrowserConsoleLevel.Error && level != BrowserConsoleLevel.NetworkError &&
            isWebGlError(message)) BrowserConsoleLevel.Error else level
}

data class BrowserCachedScript(val url: String, val size: Long = 0)

data class BrowserPageProbe(
    val nodeCount: Int? = null,
    val hasCanvas: Boolean? = null,
    val canvasCount: Int? = null,
    val hidden: Boolean? = null,
    val visibilityState: String? = null,
    val frameCount: Int? = null,
    val lastFrameMs: Long? = null,
    val sinceLastFrameMs: Long? = null,
    val hookAgeMs: Long? = null,
    val frozen: Boolean? = null,
    val devicePixelRatio: Double? = null,
    val cssWidth: Int? = null,
    val cssHeight: Int? = null,
    val cachedScripts: List<BrowserCachedScript> = emptyList(),
    val shader: BrowserShaderDiagnostics? = null,
) {
    fun frozenNow(thresholdMs: Long = 2_000L): Boolean {
        if (hidden == true || frozen == true) return true
        if (sinceLastFrameMs != null && sinceLastFrameMs >= thresholdMs) return true
        if (frameCount == 0 && (hookAgeMs ?: 0L) >= thresholdMs) return true
        return false
    }

    val staleModuleWarning: String?
        get() {
            if (cachedScripts.isEmpty()) return null
            val names = cachedScripts.take(4).joinToString(", ") { it.url.substringAfterLast('/') }
            val extra = if (cachedScripts.size > 4) " (+${cachedScripts.size - 4} more)" else ""
            return "Hard reload still served cached scripts: $names$extra. Check the preview server and reload again."
        }

    companion object {
        const val FREEZE_MS = 2_000L
    }
}

internal object BrowserPageProbeParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): BrowserPageProbe? {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        if (clean.isEmpty()) return null
        val obj = runCatching { json.parseToJsonElement(clean) as? JsonObject }.getOrNull() ?: return null
        fun prim(key: String) = obj[key] as? JsonPrimitive
        fun flag(key: String) = prim(key)?.takeUnless { it.isString }?.booleanOrNull
        fun int(key: String) = prim(key)?.let { value ->
            if (value.isString) null
            else value.intOrNull ?: value.doubleOrNull?.takeIf { it.isFinite() }?.toInt()
        }
        fun long(key: String) = prim(key)?.let { value ->
            if (value.isString) null
            else value.longOrNull ?: value.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
        }
        fun double(key: String) = prim(key)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
        fun text(key: String) = prim(key)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        val cached = (obj["cached_scripts"] as? JsonArray)?.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val url = (row["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val size = (row["size"] as? JsonPrimitive)?.let { value ->
                if (value.isString) null else value.longOrNull ?: value.doubleOrNull?.toLong()
            } ?: 0L
            BrowserCachedScript(url, size)
        }.orEmpty()
        val shaderRow = obj["shader"] as? JsonObject ?: obj["shader_diagnostics"] as? JsonObject
        val shader = shaderRow?.let { row ->
            BrowserShaderDiagnostics(
                firstError = (row["first_error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.takeIf { it.isNotBlank() },
                errors = (row["errors"] as? JsonArray)?.mapNotNull { element ->
                    (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                }.orEmpty(),
                compileErrors = (row["compile_errors"] as? JsonPrimitive)?.intOrNull ?: 0,
                linkErrors = (row["link_errors"] as? JsonPrimitive)?.intOrNull ?: 0,
                webglErrorCount = (row["webgl_error_count"] as? JsonPrimitive)?.intOrNull ?: 0,
                contextLost = (row["context_lost"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
        return BrowserPageProbe(
            nodeCount = int("nodes"),
            hasCanvas = flag("canvas"),
            canvasCount = int("canvas_count"),
            hidden = flag("hidden"),
            visibilityState = text("visibility_state"),
            frameCount = int("frame_count"),
            lastFrameMs = long("last_frame_ms"),
            sinceLastFrameMs = long("since_last_frame_ms"),
            hookAgeMs = long("hook_age_ms"),
            frozen = flag("frozen"),
            devicePixelRatio = double("dpr") ?: double("device_pixel_ratio"),
            cssWidth = int("css_width"),
            cssHeight = int("css_height"),
            cachedScripts = cached,
            shader = shader,
        )
    }
}

data class BrowserCanvasLayer(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val pixelWidth: Int = 0,
    val pixelHeight: Int = 0,
    val dataUrl: String? = null,
    val error: String? = null,
)

data class BrowserCanvasCapture(
    val layers: List<BrowserCanvasLayer> = emptyList(),
    val devicePixelRatio: Double? = null,
    val cssWidth: Int? = null,
    val cssHeight: Int? = null,
)

internal object BrowserCanvasCaptureParser {
    fun parse(raw: String): BrowserCanvasCapture? {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        if (clean.isEmpty()) return null
        val obj = runCatching { Json.parseToJsonElement(clean) as? JsonObject }.getOrNull() ?: return null
        fun prim(key: String) = obj[key] as? JsonPrimitive
        fun number(key: String) = prim(key)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
        fun int(key: String) = number(key)?.toInt()
        val layers = (obj["canvases"] as? JsonArray)?.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            fun rowNumber(key: String) = (row[key] as? JsonPrimitive)?.takeUnless { it.isString }
                ?.doubleOrNull?.takeIf { it.isFinite() } ?: 0.0
            fun rowText(key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            BrowserCanvasLayer(
                x = rowNumber("x"),
                y = rowNumber("y"),
                width = rowNumber("w"),
                height = rowNumber("h"),
                pixelWidth = rowNumber("sw").toInt(),
                pixelHeight = rowNumber("sh").toInt(),
                dataUrl = rowText("data"),
                error = rowText("error"),
            )
        }.orEmpty()
        return BrowserCanvasCapture(
            layers = layers,
            devicePixelRatio = number("dpr"),
            cssWidth = int("css_width"),
            cssHeight = int("css_height"),
        )
    }
}

data class BrowserCanvasCompositeResult(
    val captured: Int,
    val skipped: Int,
    val errors: List<String>,
) {
    val warning: String?
        get() = when {
            errors.isNotEmpty() -> "Canvas capture failed: ${errors.first()}"
            captured == 0 && skipped > 0 ->
                "The canvas returned blank pixels. Check preserveDrawingBuffer or render a frame first."
            else -> null
        }
}

internal object BrowserCanvasComposer {
    private const val MAX_CANVAS_BYTES = 8 * 1024 * 1024

    fun composite(
        target: Bitmap,
        capture: BrowserCanvasCapture,
        cssWidthFallback: Int = 0,
        cssHeightFallback: Int = 0,
    ): BrowserCanvasCompositeResult {
        val cssWidth = capture.cssWidth?.takeIf { it > 0 }
            ?: cssWidthFallback.takeIf { it > 0 } ?: target.width.coerceAtLeast(1)
        val cssHeight = capture.cssHeight?.takeIf { it > 0 }
            ?: cssHeightFallback.takeIf { it > 0 } ?: target.height.coerceAtLeast(1)
        val scaleX = target.width.toFloat() / cssWidth.toFloat()
        val scaleY = target.height.toFloat() / cssHeight.toFloat()
        val canvas = Canvas(target)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var captured = 0
        var skipped = 0
        val errors = mutableListOf<String>()
        for (layer in capture.layers) {
            if (layer.width <= 1.0 || layer.height <= 1.0) continue
            val dataUrl = layer.dataUrl
            if (dataUrl.isNullOrBlank()) {
                layer.error?.takeIf { it.isNotBlank() }?.let { errors += it.take(120) }
                skipped++
                continue
            }
            val comma = dataUrl.indexOf(',')
            if (comma < 0) {
                skipped++
                continue
            }
            val bytes = runCatching {
                Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
            }.getOrNull()
            if (bytes == null || bytes.isEmpty() || bytes.size > MAX_CANVAS_BYTES) {
                skipped++
                continue
            }
            val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            if (bitmap == null) {
                skipped++
                continue
            }
            try {
                if (isBlank(bitmap)) {
                    skipped++
                    continue
                }
                val left = (layer.x * scaleX).toFloat()
                val top = (layer.y * scaleY).toFloat()
                val right = ((layer.x + layer.width) * scaleX).toFloat()
                val bottom = ((layer.y + layer.height) * scaleY).toFloat()
                canvas.drawBitmap(bitmap, null, RectF(left, top, right, bottom), paint)
                captured++
            } finally {
                bitmap.recycle()
            }
        }
        return BrowserCanvasCompositeResult(captured, skipped, errors)
    }

    private fun isBlank(bitmap: Bitmap): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0) return true
        val cols = minOf(8, bitmap.width)
        val rows = minOf(8, bitmap.height)
        for (row in 0 until rows) {
            val y = row * (bitmap.height - 1) / (rows - 1).coerceAtLeast(1)
            for (col in 0 until cols) {
                val x = col * (bitmap.width - 1) / (cols - 1).coerceAtLeast(1)
                if ((bitmap.getPixel(x, y) ushr 24) != 0) return false
            }
        }
        return true
    }
}

internal object BrowserPageScripts {
    val hook: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.hook
    val probe: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.probe
    fun stepFrames(frames: Int): String = com.kaiser.rivet.browser.ipc.BrowserDomScripts.stepFrames(frames)
    val stepState: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.stepState
    val canvasCapture: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.canvasCapture()
    val canvasDirect: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.canvasDirect()
    val canvasPoll: String get() = com.kaiser.rivet.browser.ipc.BrowserDomScripts.canvasPoll
}

internal object BrowserFrameStepParser {
    fun parse(raw: String): Pair<Int, Boolean>? {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        if (clean.isEmpty()) return null
        val obj = runCatching { Json.parseToJsonElement(clean) as? JsonObject }.getOrNull() ?: return null
        val completed = (obj["completed"] as? JsonPrimitive)?.let { value ->
            if (value.isString) null else value.intOrNull ?: value.doubleOrNull?.toInt()
        } ?: return null
        val done = (obj["done"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
        return completed.coerceAtLeast(0) to done
    }
}
