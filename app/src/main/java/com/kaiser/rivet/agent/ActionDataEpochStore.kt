package com.kaiser.rivet.agent

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ActionDataBinding(identity: String, incarnation: String, read: Boolean, write: Boolean) {
    init {
        require(identity.isNotBlank() && incarnation.isNotBlank())
    }

    val stamp = epochDigest(listOf(identity, incarnation, read.toString(), write.toString()))
}

internal class ActionDataScope private constructor(val stamp: String) {
    companion object {
        fun capture(project: ActionDataBinding?, folders: Collection<ActionDataBinding>): ActionDataScope =
            ActionDataScope(epochDigest(listOf("rivet-data-scope/v1", project?.stamp.orEmpty()) +
                folders.map { it.stamp }.distinct().sorted()))
    }
}

private fun epochDigest(fields: List<String>): String = InternalContext.digest(buildString {
    fields.forEach { append(it.length).append(':').append(it) }
})

internal enum class ActionDataEpochAdmission { Live, Changed, Unproven, Unavailable }

internal class ActionDataEpochStore(private val root: File) {
    private val writer = DirectoryRunStorage(root)

    suspend fun admit(sessionId: String, scope: ActionDataScope, safeToPin: Boolean): ActionDataEpochAdmission =
        withContext(Dispatchers.IO) {
            if (sessionId.isBlank()) return@withContext ActionDataEpochAdmission.Unavailable
            lock.withLock {
                val name = key(sessionId)
                try {
                    val pin = readPin(name)
                    when {
                        pin == scope.stamp -> ActionDataEpochAdmission.Live
                        pin != null -> ActionDataEpochAdmission.Changed
                        !safeToPin -> ActionDataEpochAdmission.Unproven
                        else -> {
                            writer.write(name, format + scope.stamp)
                            ActionDataEpochAdmission.Live
                        }
                    }
                } catch (_: IOException) {
                    ActionDataEpochAdmission.Unavailable
                } catch (_: SecurityException) {
                    ActionDataEpochAdmission.Unavailable
                } catch (_: IllegalArgumentException) {
                    ActionDataEpochAdmission.Unavailable
                }
            }
        }

    // Only call when the underlying transcript is deleted or cleared.
    suspend fun delete(sessionId: String) {
        require(sessionId.isNotBlank())
        lock.withLock { writer.delete(key(sessionId)) }
    }

    private fun readPin(name: String): String? = try {
        Files.newInputStream(File(root, name).toPath(), LinkOption.NOFOLLOW_LINKS).buffered().use { input ->
            val bytes = ByteArray(format.length + 64) { input.read().takeIf { it >= 0 }?.toByte()
                ?: throw IOException("Incomplete data scope pin") }
            if (input.read() != -1) throw IOException("Oversized data scope pin")
            val tag = bytes.toString(Charsets.US_ASCII)
            tag.removePrefix(format).takeIf { tag.startsWith(format) && digest.matches(it) }
                ?: throw IOException("Invalid data scope pin")
        }
    } catch (_: NoSuchFileException) {
        null
    }

    private fun key(sessionId: String) = InternalContext.digest(sessionId) + ".pin"

    private companion object {
        val lock = Mutex()
        const val format = "rivet-data-epoch/v1:"
        val digest = Regex("[0-9a-f]{64}")
    }
}
