package com.kaiser.rivet.chat

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import com.kaiser.rivet.runtime.PYTHON_MARKER
import com.kaiser.rivet.runtime.PYTHON_STDLIB_VERSION
import com.kaiser.rivet.runtime.Toolchain
import com.kaiser.rivet.agent.*
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionCodec
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class FinalWireCacheTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val plan = route(ProviderType.ChatGptPlan, "gpt-6.3-astra")
    private val river = route(ProviderType.OpenAiCompatible, "deepseek-ai/DeepSeek-V4.1-Flash", "https://api.river.ai/v1")
    private val routes = listOf(
        plan, plan.copy(baseUrl = "https://proxy.invalid/v1"),
        route(ProviderType.OpenAi, "gpt-4o"),
        route(ProviderType.OpenAiCompatible, "deepseek-chat", "https://api.deepseek.com/v1"),
        route(ProviderType.OpenAiCompatible, "custom", "https://proxy.invalid/v1"),
        river,
        route(ProviderType.OpenRouter, "provider/model"),
        route(ProviderType.Anthropic, "claude-sonnet-4"),
        route(ProviderType.Gemini, "gemini-2.5-flash"),
    )
    private val tool = AgentToolDefinition("browser_shot", "Take a screenshot",
        Json.parseToJsonElement("""{"type":"object","properties":{}}""").jsonObject)
    private val bodies = mutableListOf<String>()
    private val field = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
    private val original = http.interceptors

    // Stop after the real serializer, before DNS. Even the native-only routes retain their actual shape.
    @Before fun seal() {
        val fixture = Interceptor { chain ->
            val request = chain.request()
            check(request.method == "POST")
            if (request.url.host == "api.river.ai") {
                check(request.url.encodedPath == "/v1/chat/completions")
                check(request.header("Authorization") == "Bearer fixture-only")
            }
            val body = Buffer()
            requireNotNull(request.body).writeTo(body)
            bodies += body.readUtf8()
            val events = when {
                request.url.encodedPath.endsWith("/responses") -> listOf(
                    """{"type":"response.output_text.delta","delta":"done"}""",
                    """{"type":"response.completed","response":{}}""")
                request.url.encodedPath.endsWith("/messages") -> listOf(
                    """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"done"}}""",
                    """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
                    """{"type":"message_stop"}""")
                request.url.encodedPath.endsWith(":streamGenerateContent") -> listOf(
                    """{"candidates":[{"content":{"parts":[{"text":"done"}]},"finishReason":"STOP"}]}""")
                else -> listOf("""{"choices":[{"delta":{"content":"done"},"finish_reason":"stop"}]}""", "[DONE]")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "text/event-stream")
                .body(events.joinToString("") { "data: $it\n\n" }.toResponseBody()).build()
        }
        field.set(http, listOf(fixture))
        check(http.interceptors.single() === fixture)
    }

    @After fun restore() = field.set(http, original)

    private fun route(type: ProviderType, model: String, url: String = type.defaultBaseUrl) =
        ProviderConfig("fixture", type, "Fixture", url, model).withManualVision(true)

    private fun request(route: ProviderConfig, rows: List<AgentMessage>) =
        AgentRequest(route.model, modelMessages(rows, enforceWorkspace = true, freezeSentPrefix = true),
            "Static guidance", route.reasoning, listOf(tool))

    private suspend fun send(route: ProviderConfig, rows: List<AgentMessage>): Wire {
        bodies.clear()
        val response = providerClient(route, "fixture-only").streamAgent(request(route, rows)) {}
        assertEquals("done", response.text)
        return Wire(bodies.single())
    }

    private class Wire(val raw: String) {
        private val body = Json.parseToJsonElement(raw).jsonObject
        private val key = listOf("messages", "input", "contents").single { it in body }
        val items = body.getValue(key).jsonArray.map { it.toString() }
        val settings = JsonObject(body - key).toString()

        fun prefixOf(next: Wire, label: String) {
            assertTrue("$label: envelope or tool drift", settings == next.settings)
            assertTrue("$label: missing continuation", next.items.size > items.size)
            items.indices.forEach { assertTrue("$label: prior item $it changed", items[it] == next.items[it]) }
        }
    }

    private fun pair(marker: String, path: String? = null) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall("same_id", tool.name, "{}")),
            transportState = """{"provider":"gemini","call_signatures":{"same_id":"sig_${marker.last()}"}}"""),
        AgentMessage.tools(listOf(AgentToolResult("same_id", tool.name, """{"note":"$marker"}""",
            imagePath = path, imageMime = path?.let { "image/jpeg" }))),
    )

    private fun memory(rows: List<AgentMessage>, fact: String) =
        GoalContext.updates(rows, null, GoalDocument(text = fact, state = GoalState.Active, setOn = "2026-12-01"))

    @Test fun terminalCompanionInstallDoesNotChangeAnySentRequestBytes() = runBlocking {
        val workspace = "terminal-fixture-workspace"
        val user = AgentMessage.user("Read this project and report its current state.")
        val transcript = listOf(user)
        val root = app.cacheDir.resolve("terminal-wire-fixture").apply {
            deleteRecursively()
            mkdirs()
        }
        val filenames = listOf(
            "librivet_gh.so", "librivet_curl.so", "librivet_jq.so",
            "librivet_ssh.so", "librivet_scp.so", "librivet_ssh_keygen.so",
            "librivet_rg.so", "librivet_zip.so", "librivet_unzip.so", "librivet_tar.so",
        )
        suspend fun availability(extra: Boolean): com.kaiser.rivet.runtime.ToolchainAvailability {
            val directory = root.resolve(if (extra) "with" else "without").apply { mkdirs() }
            val files = directory.resolve("files").apply { mkdirs() }
            val native = directory.resolve("native").apply { mkdirs() }
            val python = files.resolve("toolchain/python")
            python.resolve("lib/python3.12").mkdirs()
            python.resolve("lib/python3.12/os.py").createNewFile()
            python.resolve("bin").mkdirs()
            python.resolve("bin/pip").createNewFile()
            python.resolve("SYMLINKS.manifest").createNewFile()
            python.resolve(PYTHON_MARKER).writeText(PYTHON_STDLIB_VERSION)
            for (name in listOf("libbusybox.so", "libpython3.so", "librivetfetch.so") +
                if (extra) filenames else emptyList()) {
                val target = native.resolve(name)
                target.createNewFile()
                check(target.setExecutable(true, true))
            }
            val context = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir() = files
                override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply {
                    nativeLibraryDir = native.absolutePath
                }
            }
            val chain = Toolchain(context)
            assertNull(chain.ensurePrepared())
            return chain.availability()
        }
        suspend fun sendWithToolchain(
            route: ProviderConfig,
            availability: com.kaiser.rivet.runtime.ToolchainAvailability,
        ): Wire {
            bodies.clear()
            val rows = transcript + ToolchainContext.updates(transcript, workspace, availability)
            val request = AgentRequest(
                route.model,
                modelMessages(rows, workspace, enforceWorkspace = true, freezeSentPrefix = true),
                "Static guidance", route.reasoning, AgentToolExecutor.definitions,
            )
            val response = providerClient(route, "fixture-only").streamAgent(request) {}
            assertEquals("done", response.text)
            return Wire(bodies.single())
        }
        try {
            val without = availability(extra = false)
            val with = availability(extra = true)
            assertEquals(without.downloads, with.downloads)
            for ((index, route) in routes.withIndex()) {
                val before = sendWithToolchain(route, without)
                val after = sendWithToolchain(route, with)
                assertTrue(route.model, "Toolchain availability" in before.raw)
                assertEquals(route.model, before.raw, after.raw)
                fingerprints("terminal-wire-$index-" + route.type.name + "-" +
                    route.model.replace(Regex("[^a-zA-Z0-9]+"), "_"), before, after)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun appendedMemoryAndReusedCallIdsDoNotRewriteTheFirstExchange() = runBlocking {
        val first = memory(emptyList(), "fact_A") + AgentMessage.user("inspect") + pair("receipt_A")
        val answered = first + AgentMessage.assistant("noted")
        val next = answered + memory(answered, "fact_B") + AgentMessage.user("continue") + pair("receipt_B")
        val reopened = AgentSessionCodec.decode(AgentSessionCodec.encode(next).value)
        assertTrue(memory(reopened, "fact_B").isEmpty())
        for (route in routes) {
            val before = send(route, first)
            val after = send(route, next)
            before.prefixOf(after, route.model)
            for (part in listOf("fact_A", "fact_B", "receipt_A", "receipt_B")) {
                assertEquals(route.model, 1, after.items.count { part in it })
            }
            assertEquals(route.model, 2, after.items.count { "same_id" in it })
            assertEquals(route.model, 2, after.items.count { "call_rivet_1" in it })
            if (route.type == ProviderType.Gemini) {
                assertTrue(after.items.single { "sig_B" in it }.contains("call_rivet_1"))
            }
            val repeated = send(route, reopened)
            assertTrue(route.model, after.raw == repeated.raw)
            assertTrue(route.model, after.raw == withContext(ModelRetry) { send(route, reopened) }.raw)
            if (route == river) {
                fingerprints("river-repeat", before, after, repeated)
            }
        }
    }

    @Test fun aNewObservedTimeNeverRewritesTheAlreadySentRiverPrefix() = runBlocking {
        val facts = RuntimeSnapshot.Facts(null, emptyList(), AutonomyMode.Ask, false)
        fun observation(value: RuntimeSnapshot.Facts, at: String): AgentMessage {
            val text = RuntimeSnapshot.render(value, Instant.parse(at))
            return InternalContext(kind = RuntimeSnapshot.KIND, content = text,
                digest = InternalContext.digest(text)).event()
        }
        val before = listOf(AgentMessage.user("Inspect"), observation(facts, "2026-12-16T10:00:00Z"))
        val first = send(river, before)
        assertTrue(RuntimeSnapshot.updates(before, null, facts).isEmpty())
        val unchanged = send(river, before)
        assertEquals(first.raw, unchanged.raw)
        val after = before + AgentMessage.assistant("Done") + AgentMessage.user("Inspect again") +
            observation(facts.copy(jobs = listOf("verified fixture")), "2026-12-16T10:04:00Z")
        val changed = send(river, after)
        first.prefixOf(changed, "River clock")
        fingerprints("river-clock", first, unchanged, changed)
    }

    @Test fun durableImagesStayInTheirOriginalWirePositionsAcrossTurns() = runBlocking {
        val firstPhoto = File(app.cacheDir, "photo-one.png")
        val secondPhoto = File(app.cacheDir, "photo-two.png")
        val projectImage = File(app.cacheDir, "project-one.png")
        try {
            for ((index, file) in listOf(firstPhoto, secondPhoto, projectImage).withIndex()) {
                val bitmap = Bitmap.createBitmap(3 + index, 3, Bitmap.Config.ARGB_8888)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
            }
            val first = listOf(
                AgentMessage.user("First photo").copy(userImagePath = firstPhoto.path),
                AgentMessage.assistant("Seen"),
                AgentMessage.assistant("", listOf(AgentToolCall("read_1", "read_image", "{}"))),
                AgentMessage.tools(listOf(AgentToolResult("read_1", "read_image", """{"path":"project-one.png"}""",
                    projectImages = listOf(ProjectImageInput("project-one.png", projectImage.path))))),
            )
            val next = first + AgentMessage.assistant("Done") +
                AgentMessage.user("Second photo").copy(userImagePath = secondPhoto.path)
            for (route in routes) {
                val before = send(route, first)
                val after = send(route, next)
                val beforeRaw = before.raw.toByteArray(Charsets.UTF_8)
                val afterRaw = after.raw.toByteArray(Charsets.UTF_8)
                var rawCommon = 0
                while (rawCommon < minOf(beforeRaw.size, afterRaw.size) &&
                    beforeRaw[rawCommon] == afterRaw[rawCommon]) rawCommon++
                val rawBeforeContext = beforeRaw.copyOfRange(maxOf(0, rawCommon - 32), minOf(beforeRaw.size, rawCommon + 32))
                    .toString(Charsets.UTF_8)
                val rawAfterContext = afterRaw.copyOfRange(maxOf(0, rawCommon - 32), minOf(afterRaw.size, rawCommon + 32))
                    .toString(Charsets.UTF_8)
                val beforeItems = before.items.joinToString(",").toByteArray(Charsets.UTF_8)
                val afterItems = after.items.joinToString(",").toByteArray(Charsets.UTF_8)
                var itemCommon = 0
                while (itemCommon < minOf(beforeItems.size, afterItems.size) &&
                    beforeItems[itemCommon] == afterItems[itemCommon]) itemCommon++
                val priorItemsEqual = before.items.indices.all { before.items[it] == after.items[it] }
                println("PREFIX_DIFF route=${route.type}/${route.model} bodyBytes=${beforeRaw.size}->" +
                    "${afterRaw.size} items=${before.items.size}->${after.items.size} " +
                    "beforeSha=${InternalContext.digest(before.raw)} afterSha=${InternalContext.digest(after.raw)} " +
                    "rawCommonBytes=$rawCommon firstRawDiffByte=$rawCommon " +
                    "beforeByte=${beforeRaw.getOrNull(rawCommon)?.toInt()?.and(0xff)} " +
                    "afterByte=${afterRaw.getOrNull(rawCommon)?.toInt()?.and(0xff)} " +
                    "rawBeforeContext=${rawBeforeContext.replace("\n", "\\n")} " +
                    "rawAfterContext=${rawAfterContext.replace("\n", "\\n")} " +
                    "itemCommonBytes=$itemCommon beforeItemBytes=${beforeItems.size} " +
                    "priorItemsEqual=$priorItemsEqual")
                before.prefixOf(after, route.model)
                assertTrue(route.model, priorItemsEqual)
                assertTrue(route.model, itemCommon == beforeItems.size)
            }
        } finally {
            firstPhoto.delete()
            secondPhoto.delete()
            projectImage.delete()
        }
    }

    @Test fun screenshotsStayInTheirOriginalWirePositionsAndNewPhotosExtendThePrefix() = runBlocking {
        val image = File(app.cacheDir, "first.png")
        val other = File(app.cacheDir, "second.png")
        try {
            for ((index, file) in listOf(image, other).withIndex()) {
                val bitmap = Bitmap.createBitmap(3 + index, 3, Bitmap.Config.ARGB_8888)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
            }
            val first = listOf(AgentMessage.user("inspect")) + pair("text_receipt", image.path)
            val next = first + AgentMessage.assistant("noted") + AgentMessage.user("continue")
            val photo = AgentMessage.user("first photo").copy(userImagePath = image.path)
            val shared = listOf(AgentMessage.user("start"), AgentMessage.assistant("ok"), photo)
            val text = shared + AgentMessage.assistant("noted") + AgentMessage.user("question")
            val replaced = text + AgentMessage.assistant("ok") + photo.copy(text = "new photo", userImagePath = other.path)
            for (route in routes) {
                val shot = send(route, first)
                val later = send(route, next)
                assertTrue(route.model, "image/jpeg" in shot.items.last())
                assertTrue(route.model, "image/jpeg" in later.raw)
                assertTrue(route.model, "text_receipt" in later.raw)
                shot.prefixOf(later, route.model)
                val attached = send(route, shared)
                attached.prefixOf(send(route, text), route.model)
                val swapped = send(route, replaced)
                val i = attached.items.lastIndex
                assertTrue(route.model, "image/jpeg" in attached.items[i])
                assertTrue(route.model, "first photo" in swapped.items[i])
                assertTrue(route.model, "image/jpeg" in swapped.items[i])
                assertEquals(route.model, 2, swapped.items.count { "image/jpeg" in it })
                attached.prefixOf(swapped, route.model)
            }
        } finally {
            image.delete()
            other.delete()
        }
    }

    @Test fun longSessionWithScreenshotsAndContinueTurnsKeepsTheFullPrefixByteStable() = runBlocking {
        val image = File(app.cacheDir, "long-shot.png")
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
            var history = listOf(AgentMessage.user("Inspect this project"))
            val requests = mutableListOf<List<AgentMessage>>()
            requests += history
            repeat(3) { turn ->
                val call = AgentToolCall("read_$turn", "read_file", "{}")
                val result = AgentToolResult(call.id, call.name, """{"text":"${"page $turn ".repeat(900)}"}""")
                history = history + listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(result)))
                requests += history
                history = history + pair("shot_$turn", image.path)
                requests += history
                history = history + AgentMessage.assistant("Noted turn $turn")
                requests += history
                history = history + AgentMessage.user("continue")
                requests += history
            }
            val failures = mutableListOf<String>()
            for (route in routes) {
                var previous: Wire? = null
                var previousRaw = ByteArray(0)
                var reusedBytes = 0L
                var totalBytes = 0L
                var violations = 0
                var firstBreak: String? = null
                requests.forEachIndexed { index, messages ->
                    val current = send(route, messages)
                    val raw = current.raw.toByteArray(Charsets.UTF_8)
                    previous?.let { prior ->
                        try {
                            prior.prefixOf(current, "${route.model} turn $index")
                        } catch (failure: AssertionError) {
                            violations++
                            if (firstBreak == null) firstBreak = "turn $index: ${failure.message}"
                        }
                        var common = 0
                        val limit = minOf(previousRaw.size, raw.size)
                        while (common < limit && previousRaw[common] == raw[common]) common++
                        reusedBytes += common.toLong()
                    }
                    totalBytes += raw.size.toLong()
                    previous = current
                    previousRaw = raw
                }
                println("CACHE_LONG_SESSION route=${route.type}/${route.model}/${route.baseUrl} requests=${requests.size} " +
                    "reusedPrefixBytes=$reusedBytes totalPrefixBytes=$totalBytes " +
                    "reuseRatio=${if (totalBytes > 0) "%.4f".format(reusedBytes.toDouble() / totalBytes) else "0"} " +
                    "prefixViolations=$violations firstBreak=${firstBreak ?: "none"}")
                if (violations != 0) failures += "${route.model}: ${firstBreak ?: "none"}"
                assertTrue(route.model, reusedBytes > 0 && reusedBytes <= totalBytes)
            }
            assertTrue("prefix broke: $failures", failures.isEmpty())
        } finally {
            image.delete()
        }
    }

    @Test fun compactionChangesHistoryOnceAndKeepsTheLatestMemoryAndPair() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val db = CodingSessions(app)
        val id = requireNotNull(db.load().id)
        val old = memory(emptyList(), "old_fact") + AgentMessage.user("x".repeat(84000)) +
            AgentMessage.assistant("noted")
        val history = old + memory(old, "current_fact") + AgentMessage.user("inspect") + pair("recent_receipt")
        db.save(history, interrupted = false)
        val config = plan.withManualContextWindow(32768)
        var summaries = 0
        val summarizer = object : ProviderClient by providerClient(config, "fixture-only") {
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                assertEquals(RequestPurpose.Compaction, request.purpose)
                summaries++
                return AgentResponse(text = """{"OPEN THREADS":["inspect"]}""")
            }
        }
        val context = ContextPreparation(db, id, summarizer, config, "fixture", "", useRequestEstimate = true) {
            rows, _ -> request(config, rows)
        }
        val compacted = context.prepare(history)
        assertEquals(1, summaries)
        val restored = CodingSessions(app).load(id)
        assertTrue(restored.summary.isNotBlank())
        val following = restored.messages + AgentMessage.assistant("done") + AgentMessage.user("continue")
        for (route in routes) {
            val prior = send(route, history)
            val reset = send(route, compacted)
            assertTrue(route.model, prior.settings == reset.settings)
            assertTrue(route.model, reset.raw.length < prior.raw.length)
            assertTrue(route.model, "current_fact" in reset.raw && "recent_receipt" in reset.raw)
            assertFalse(route.model, "old_fact" in reset.raw)
            assertTrue(route.model, reset.raw == send(route, restored.messages).raw)
            val appended = send(route, following)
            reset.prefixOf(appended, route.model)
            if (route == river) fingerprints("river-compact", prior, reset, appended)
        }
    }

    private fun fingerprints(group: String, vararg requests: Wire) {
        requests.forEachIndexed { index, request ->
            println("MATCHED_WIRE $group/${index + 1} bytes=${request.raw.toByteArray(Charsets.UTF_8).size} " +
                "sha256=${InternalContext.digest(request.raw)}")
        }
    }
}
