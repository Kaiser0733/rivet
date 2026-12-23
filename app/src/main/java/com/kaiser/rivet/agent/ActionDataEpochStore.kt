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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.kaiser.rivet.plugin.PackRef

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

@Serializable
internal data class EpochResource(val name: String, val digest: String, val pack: PackRef? = null)

@Serializable
internal data class ResourcePin(val route: String, val resources: List<EpochResource>)

internal fun ComposerRoutePin.resourceDigest(): String =
    InternalContext.digest(Json.encodeToString(ComposerRoutePin.serializer(), this))

internal data class EpochPin(val stamp: String, val resources: ResourcePin? = null)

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
                        pin?.stamp == scope.stamp -> ActionDataEpochAdmission.Live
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
        lock.withLock {
            writer.delete(key(sessionId))
            writer.delete(key(sessionId) + ".recipient")
        }
    }

    suspend fun snapshot(scope: String): EpochPin = withContext(Dispatchers.IO) {
        lock.withLock { checkNotNull(readPin(key(scope))) }
    }

    // A /compact switch may not leave a human row to recover the route from.
    // This hint never substitutes for the protected digest or its revision list.
    suspend fun lastRecipient(scope: String, digest: String): ComposerRoutePin? = withContext(Dispatchers.IO) {
        val file = File(root, key(scope) + ".recipient")
        val text = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use {
            com.kaiser.rivet.workspace.WorkspaceText.readBounded(it, MAX_BYTES).decodeToString()
        }
        Json.decodeFromString(ComposerRoutePin.serializer(), text).takeIf { it.resourceDigest() == digest }
    }

    suspend fun moveRecipient(scope: String, expected: EpochPin, to: ComposerRoutePin): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val name = key(scope)
                val prior = expected.resources ?: return@withLock false
                if (readPin(name) != expected) return@withLock false
                val route = Json.encodeToString(ComposerRoutePin.serializer(), to)
                if (route.toByteArray().size > MAX_BYTES) return@withLock false
                writer.write("$name.recipient", route)
                writeResources(name, expected.stamp, prior.copy(route = to.resourceDigest()))
            }
        }

    // Store the route and revisions in the same atomic record as the folder scope.
    // Otherwise a missing optional file could make protected history look unrestricted.
    suspend fun resources(scope: String, route: String, add: EpochResource? = null): List<EpochResource>? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val name = key(scope)
                val pin = readPin(name) ?: return@withLock null
                val existing = pin.resources
                if (existing != null && existing.route != route) return@withLock null
                val prior = existing?.resources.orEmpty()
                if (add == null || add in prior) return@withLock prior
                if (prior.size >= 64) return@withLock null
                val next = ResourcePin(route, prior + add)
                next.resources.takeIf { writeResources(name, pin.stamp, next) }
            }
        }

    /**
     * Atomically replace one protected resource list (pruning stale app-owned or removed pins).
     * Uses the v1 pin when the last resource is gone so the scope stamp remains protected.
     */
    suspend fun replaceResources(
        scope: String,
        expected: EpochPin,
        route: String,
        resources: List<EpochResource>,
    ): EpochPin? = withContext(Dispatchers.IO) {
        lock.withLock {
            val name = key(scope)
            if (readPin(name) != expected) return@withLock null
            val prior = expected.resources ?: return@withLock null
            if (prior.route != route || resources.size > 64) return@withLock null
            if (resources.isEmpty()) {
                writer.write(name, format + expected.stamp)
                EpochPin(expected.stamp, null)
            } else {
                val next = ResourcePin(route, resources)
                if (writeResources(name, expected.stamp, next)) EpochPin(expected.stamp, next) else null
            }
        }
    }

    private suspend fun writeResources(name: String, stamp: String, next: ResourcePin): Boolean {
        val text = protectedFormat + stamp + "\n" + Json.encodeToString(ResourcePin.serializer(), next)
        if (text.toByteArray().size > MAX_BYTES) return false
        writer.write(name, text)
        return true
    }

    private fun readPin(name: String): EpochPin? = try {
        Files.newInputStream(File(root, name).toPath(), LinkOption.NOFOLLOW_LINKS).buffered().use { input ->
            val bytes = com.kaiser.rivet.workspace.WorkspaceText.readBounded(input, MAX_BYTES)
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val tag = text.substringBefore('\n')
            // A truncated protected record must never reopen as an unrestricted v1 pin.
            val prefix = if (text == tag) format else protectedFormat
            val stamp = tag.removePrefix(prefix).takeIf { tag.startsWith(prefix) && digest.matches(it) }
                ?: throw IOException("Invalid data scope pin")
            val ref = if (prefix == format) null else
                Json.decodeFromString(ResourcePin.serializer(), text.substringAfter('\n')).also {
                    require(digest.matches(it.route) && it.resources.size in 1..64)
                    require(it.resources.all { ref -> digest.matches(ref.digest) && ref.name.length in 1..128 })
                }
            EpochPin(stamp, ref)
        }
    } catch (_: com.kaiser.rivet.workspace.WorkspaceFailure) {
        throw IOException("Oversized data scope pin")
    } catch (_: NoSuchFileException) {
        null
    }

    private fun key(sessionId: String) = InternalContext.digest(sessionId) + ".pin"

    private companion object {
        const val MAX_BYTES = 64 * 1024
        val lock = Mutex()
        const val format = "rivet-data-epoch/v1:"
        const val protectedFormat = "rivet-data-epoch/v2:"
        val digest = Regex("[0-9a-f]{64}")
    }
}
