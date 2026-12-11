package com.kaiser.rivet.browser

import android.net.Uri
import android.webkit.WebChromeClient.FileChooserParams
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred

internal data class BrowserUploadFile(val uri: Uri, val name: String, val size: Long, val mimeType: String)
internal data class BrowserUploadTarget(val url: String, val origin: String, val revision: Long, val runId: String?)

internal class UploadInput(val mode: Int, val capture: Boolean, val accept: List<String>) {
    fun check(files: List<BrowserUploadFile>) {
        if (capture) throw BrowserFailure("browser_upload_capture", "This input needs camera capture. Rivet cannot capture a file for it.")
        if (mode != FileChooserParams.MODE_OPEN && mode != FileChooserParams.MODE_OPEN_MULTIPLE) {
            throw BrowserFailure("browser_upload_mode", "This chooser does not open ordinary files.")
        }
        if (files.size > 1 && mode != FileChooserParams.MODE_OPEN_MULTIPLE) {
            throw BrowserFailure("browser_upload_multiple", "This input accepts one file, not ${files.size}.")
        }
        val types = tokens(accept)
        for (file in files) {
            if (types.isNotEmpty() && types.none { matches(file, it) }) {
                throw BrowserFailure("browser_upload_type", "${file.name} (${file.mimeType}) does not match the input's accepted types. Nothing sent.")
            }
        }
    }

    companion object {
        private val extension = Regex("""\.[a-z0-9][a-z0-9.+_-]*""")
        private val mimePart = Regex("""[a-z0-9!#$&^_.+%-]+""")

        fun tokens(accept: List<String>): List<String> {
            if (accept.size > 128 || accept.sumOf { it.length.toLong() } > 4096) {
                throw BrowserFailure("browser_upload_type", "The input has too many accepted types to check. Nothing sent.")
            }
            return accept.flatMap { it.split(',') }.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        }

        private fun matches(file: BrowserUploadFile, token: String): Boolean {
            if (token == "*/*") return true
            if (extension.matches(token)) return file.name.endsWith(token, ignoreCase = true)
            val media = token.substringBefore('/')
            val subtype = token.substringAfter('/', "")
            if (!mimePart.matches(media) || !(subtype == "*" || mimePart.matches(subtype))) return false
            val mime = file.mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
            return token == mime || subtype == "*" && mime.startsWith("$media/")
        }
    }
}

internal class BrowserUploads(private val now: () -> Long) {
    class Pending(
        val target: BrowserUploadTarget,
        val files: List<BrowserUploadFile>,
        val marker: String,
        val deadline: Long,
        val active: () -> Boolean,
        val actionAllowed: suspend () -> Boolean,
        val onHandoff: () -> Unit,
    ) {
        val reply = CompletableDeferred<List<BrowserUploadFile>>()
        var dispatched = false

        suspend fun outcomeAtTimeout(): List<BrowserUploadFile> {
            if (reply.isCompleted) return reply.await()
            throw expired()
        }
    }

    private var revision = 0L
    @Volatile var documentId = 0L
        private set
    private var current: Pending? = null
    private var owner: String? = null

    @Synchronized fun bind(runId: String?) {
        owner = runId
        invalidate(pageChanged(), documentChanged = false)
    }

    @Synchronized fun owns(runId: String) = owner == runId

    @Synchronized fun target(url: String): BrowserUploadTarget {
        val origin = BrowserEvalPolicy.originOf(url)
            ?: throw BrowserFailure("browser_upload_page", "Open the upload page in visual mode first.")
        return BrowserUploadTarget(url, origin, revision, owner)
    }

    @Synchronized fun invalidate(why: BrowserFailure, documentChanged: Boolean = true) {
        if (documentChanged) documentId++
        revision++
        current?.let { current = null; it.reply.completeExceptionally(why) }
    }

    fun stage(target: BrowserUploadTarget, files: List<BrowserUploadFile>,
              active: () -> Boolean, onHandoff: () -> Unit): Pending =
        stage(target, files, active, { true }, onHandoff)

    @Synchronized fun stage(target: BrowserUploadTarget, files: List<BrowserUploadFile>,
                            active: () -> Boolean, actionAllowed: suspend () -> Boolean,
                            onHandoff: () -> Unit): Pending {
        if (target.revision != revision || target.runId == null || owner != target.runId) throw pageChanged()
        if (current != null) throw BrowserFailure("browser_busy", "Another upload is still waiting for its chooser.")
        if (files.size !in 1..8 || files.any { it.uri.scheme != "content" || it.size < 0 || it.name.isBlank() }) {
            throw BrowserFailure("browser_upload_file", "Choose one to eight readable files.")
        }
        return Pending(target, files.toList(), MARKER + UUID.randomUUID(), now() + TIMEOUT_MS, active, actionAllowed, onHandoff)
            .also { current = it }
    }

    @Synchronized fun dispatch(p: Pending) {
        if (current !== p || !p.active() || now() >= p.deadline) throw expired()
        p.dispatched = true
    }

    @Synchronized fun forget(p: Pending) {
        if (current === p) current = null
    }

    @Synchronized fun pendingForChooser(): Pending? = current

    // The UI may finish checking the app grant after this chooser was replaced.
    @Synchronized fun agentChooser(expected: Pending, live: BrowserUploadTarget?, spec: UploadInput,
                                   authorized: Boolean, deliver: (Array<Uri>?) -> Unit) {
        if (current !== expected) {
            deliver(null)
            return
        }
        if (!authorized) {
            current = null
            expected.reply.completeExceptionally(BrowserFailure("browser_upload_scope_changed",
                "The folder or task changed. No files were offered."))
            deliver(null)
            return
        }
        chooser(live, user = false, spec, deliver)
    }

    // Android does not identify the input. The approved page supplies a per-attempt marker.
    @Synchronized fun chooser(live: BrowserUploadTarget?, user: Boolean, spec: UploadInput,
                              deliver: (Array<Uri>?) -> Unit): Boolean {
        val p = current
        current = null
        if (user) {
            p?.reply?.completeExceptionally(userDriving())
            if (spec.accept.none(TAGGED::containsMatchIn)) return false
            deliver(null)
            return true
        }
        if (p == null) {
            deliver(null)
            return true
        }
        try {
            val types = UploadInput.tokens(spec.accept)
            if (live != p.target || p.target.runId != owner || p.target.revision != revision) throw pageChanged()
            if (!p.active() || now() >= p.deadline) throw expired()
            if (!p.dispatched || p.marker !in types) throw BrowserFailure("browser_upload_chooser",
                "A different file chooser opened. Nothing sent.")
            UploadInput(spec.mode, spec.capture, types.filterNot { it == p.marker }).check(p.files)
        } catch (failure: BrowserFailure) {
            p.reply.completeExceptionally(failure)
            deliver(null)
            return true
        }
        try {
            p.onHandoff()
            deliver(p.files.map { it.uri }.toTypedArray())
            p.reply.complete(p.files)
        } catch (_: RuntimeException) {
            p.reply.completeExceptionally(BrowserFailure("browser_upload_handoff",
                "The file chooser did not confirm delivery. Check the page before trying again."))
        }
        return true
    }

    companion object {
        const val TIMEOUT_MS = 5_000L
        const val MARKER = "application/x-rivet-upload-"
        private val TAGGED = Regex("""(?:^|,)\s*${MARKER}[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\s*(?=,|$)""", RegexOption.IGNORE_CASE)
        fun expired() = BrowserFailure("browser_upload_expired", "The upload expired without a matching chooser. Nothing sent.")
        fun pageChanged() = BrowserFailure("browser_upload_page", "The upload page or browser session changed. Check the page and choose the files again.")
        fun userDriving() = BrowserFailure("browser_user_driving", "The user is driving the browser. Ask them to hand it back.")
    }
}
