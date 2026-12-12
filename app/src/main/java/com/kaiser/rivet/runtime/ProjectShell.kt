package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex

// Only the admitted coordinator borrows state across turns. No shell process,
// file descriptor, credential helper or Python permit survives a command.
internal class ShellSessions {
    private data class Scope(
        val workspace: String, val stamp: String, val route: ComposerRoutePin, val mode: AutonomyMode,
    )
    private val slots = LinkedHashMap<String, Pair<Scope, ProjectShell>>(16, 0.75f, true)

    @Synchronized fun bind(
        session: String, workspace: String, stamp: String, route: ComposerRoutePin, mode: AutonomyMode,
    ): ProjectShell {
        val scope = Scope(workspace, stamp, route, mode)
        slots[session]?.takeIf { it.first == scope }?.let { return it.second }
        val shell = ProjectShell(workspace)
        slots[session] = scope to shell
        if (slots.size > 16) slots.remove(slots.keys.first())
        return shell
    }

    @Synchronized fun forget(session: String) { slots.remove(session) }
}

internal suspend fun currentShell(): ProjectShell? {
    val turn = currentCoroutineContext()[TurnRunContext] ?: return null
    return turn.shell?.takeIf { it.workspace == turn.workspaceId }
}

// Preparation can suspend on a mirror or host gate after the initial approval check.
// Carry the exact reviewed snapshot until we hold the command lease.
internal class ShellReview(val state: ProjectShell.State?) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<ShellReview>
    override val key: CoroutineContext.Key<*> get() = Key
}

internal class ProjectShell(val workspace: String) {
    class State(
        val cwd: String = "",
        val directoryKey: String? = null,
        val exports: Map<String, String> = emptyMap(),
        val history: List<String> = emptyList(),
        val persistent: Boolean = false,
    )
    val lease = Mutex()
    @Volatile var state = State()
        private set

    fun complete(
        command: String, root: File, frame: ShellFrame?, receipt: RuntimeCommandResult,
        sensitive: (String) -> Boolean,
    ): RuntimeCommandResult {
        if (receipt.timedOut || receipt.error != null || receipt.memoryLimit || receipt.tooManyChildren ||
            receipt.exitCode != 0) return receipt
        val previous = state
        if (command.trim() == "rivet-session") {
            state = State(previous.cwd, previous.directoryKey, previous.exports, previous.history, persistent = true)
            return receipt
        }
        val history = if (command.trim() == "history") previous.history
            else (previous.history + summary(command)).takeLast(24)
        val next = frame?.read(root, history, sensitive)
        if (frame != null && next == null) return receipt.copy(
            toolchainWarning = receipt.toolchainWarning ?: "Shell state not saved. The command was not repeated.")
        state = next ?: State(previous.cwd, previous.directoryKey, previous.exports, history, previous.persistent)
        return receipt.copy(cwd = next?.cwd ?: receipt.cwd)
    }

    private fun summary(command: String): String {
        val text = command.trim()
        // History is for orientation, not re-execution. Never retain argument values.
        if (text in setOf("pwd", "ls", "ls -a", "ls -l", "ls -la", "git status")) return text
        val verb = text.takeWhile { it.isLetterOrDigit() || it == '-' }
        return if (verb in setOf("export", "cd", "unset", "python", "python3", "pip", "pip3", "wget",
                "curl", "ls", "git", "echo", "printf", "cat", "grep", "mkdir")) "$verb …" else "[command]"
    }
}

// FD 9 is never included in stdout, stderr, the command spool or the project.
internal class ShellFrame private constructor(
    private val names: List<String>,
    private val persistent: Boolean,
    private val controls: String,
) : OutputStream(), CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<ShellFrame> {
        private val mutation = Regex("""(?:^|[;\s|&])(?:cd|export|unset)(?:\s|$)""")
        private val exported = Regex("""(?:^|[;\s|&])export[ \t]+([^;\r\n|&]+)""")
        private val assignment = Regex("""(?:^|[ \t])([A-Za-z][A-Za-z0-9_]{0,47})(?==|$)""")
        private val permitId = Regex("[0-9a-f]{32}")
        private val reserved = Regex(
            """^(?:RIVET|HOME|PATH|PWD|OLDPWD|CDPATH|SHELL|ENV|BASH|KSH|SHLVL|TERM|TMP|TEMP|LANG|LC_|IFS|LD_|DYLD_|GIT|SSH|SSL|CURL|REQUESTS|PIP|PYTHON|ANDROID|JAVA|NODE|HTTP|HTTPS|NO_PROXY|ALL_PROXY|XDG|BUNDLE|RUBY|PERL|MAKE|EDITOR|PAGER|PS[0-9])|KEY|AUTH|CRED|COOKIE|PASS|TOKEN|SECRET|SESSION|PROXY|CERT|PRIVATE|BEARER|SIGNATURE""",
            RegexOption.IGNORE_CASE)
        fun forCommand(command: String, state: ProjectShell.State?): ShellFrame? {
            val persistent = state?.persistent == true
            val controls = "history" in command || "rivet-reset" in command || "rivet-session" in command
            if (!controls && !(persistent && mutation.containsMatchIn(command))) return null
            val keys = exported.findAll(command).flatMap { assignment.findAll(it.groupValues[1].trim()) }
                .map { it.groupValues[1] }.filterNot(reserved::containsMatchIn)
            val names = (state?.exports.orEmpty().keys.asSequence() + keys).distinct().take(24).toList()
            return ShellFrame(if (persistent) names else emptyList(), persistent,
                if (controls) shellControls(state, names) else "")
        }
    }

    override val key: CoroutineContext.Key<*> get() = Key
    private val bytes = ByteArrayOutputStream()
    private var overflow = false

    override fun write(b: Int) {
        if (bytes.size() < 16 * 1024) bytes.write(b) else overflow = true
    }

    fun wrap(command: String): String {
        // Only identifier names enter this script. Values cross exec as data, never shell text.
        val fields = names.joinToString(" ") { "\"\${$it+x}\" \"\${$it-}\"" }
        val save = """{ set +x; command -p printf '%s\0' "${'$'}{_rivet_change-}" "$(command -p pwd -P)" $fields done; } >&9 2>/dev/null"""
        return "trap " + "'" + save.replace("'", "'\\''") + "' EXIT\n" + controls + command
    }

    fun read(root: File, history: List<String>, sensitive: (String) -> Boolean): ProjectShell.State? {
        if (overflow) return null
        val fields = bytes.toString("UTF-8").split('\u0000')
        if (fields.size != 4 + 2 * names.size || fields.last() != "" || fields[fields.lastIndex - 1] != "done") return null
        if (fields.first() == "reset") return ProjectShell.State()
        val records = if (fields.first() == "clear") emptyList() else history
        if (!persistent) return ProjectShell.State(history = records)
        val directory = File(fields[1])
        val relative = runCatching {
            if (!directory.isAbsolute || !directory.isDirectory || directory.canonicalFile != directory) return null
            WorkspacePath.parse(directory.relativeTo(root.canonicalFile).path).value
        }.getOrNull() ?: return null
        val exports = mutableMapOf<String, String>()
        for ((index, name) in names.withIndex()) {
            val value = fields[3 + index * 2]
            if (fields[2 + index * 2] == "x" && value.length <= 256 &&
                value.none(Char::isISOControl) && !sensitive(value) && !permitId.containsMatchIn(value) &&
                "/.python-runs/" !in value && CommandRedactor.redact(value) == value) exports[name] = value
        }
        return ProjectShell.State(relative, worktreeCwdKey(directory.path), exports, records, persistent = true)
    }
}
