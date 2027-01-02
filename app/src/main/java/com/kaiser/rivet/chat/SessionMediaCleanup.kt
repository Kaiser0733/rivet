package com.kaiser.rivet.chat

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import java.io.File

internal object SessionMediaCleanup {
    private val migratedDirs = listOf("shared-in", "video-input", "project-vision")
    private val sharedMediaDirs = listOf("video-input", "project-vision", "browser-shots")

    fun collectMediaPaths(messages: Iterable<AgentMessage>): Set<String> = buildSet {
        for (message in messages) {
            message.userImagePath?.takeIf { it.isNotBlank() }?.let(::add)
            for (path in message.userImagePaths) {
                if (path.isNotBlank()) add(path)
            }
            for (media in message.mediaInputs) {
                if (media.path.isNotBlank()) add(media.path)
            }
            for (video in message.videoAttachments) {
                video.path?.takeIf { it.isNotBlank() }?.let(::add)
            }
            for (result in message.toolResults) {
                result.imagePath?.takeIf { it.isNotBlank() }?.let(::add)
                for (image in result.projectImages) {
                    if (image.cachePath.isNotBlank()) add(image.cachePath)
                }
                for (frame in result.videoFrames) {
                    if (frame.cachePath.isNotBlank()) add(frame.cachePath)
                }
                for (media in result.mediaInputs) {
                    if (media.path.isNotBlank()) add(media.path)
                }
            }
        }
    }

    fun cleanupDeletedSession(
        app: Application,
        sessionId: String,
        deletedSessionPaths: Set<String>,
        survivingPaths: Set<String>,
    ) {
        if (!validSessionId(sessionId)) return
        val filesRoot = canonical(app.filesDir) ?: return
        val cacheRoot = canonical(app.cacheDir) ?: return
        val migratedPairs = migratedDirs.mapNotNull { dir ->
            val cacheDir = canonical(File(cacheRoot, dir)) ?: return@mapNotNull null
            val filesDir = canonical(File(filesRoot, dir)) ?: return@mapNotNull null
            cacheDir to filesDir
        }
        val protected = buildSet {
            for (raw in survivingPaths) {
                for (alias in expandAliases(raw, migratedPairs)) {
                    add(alias.path)
                }
            }
        }

        val ownedInboxes = listOf(
            File(app.filesDir, "shared-in/inbox/session-$sessionId"),
            File(app.cacheDir, "shared-in/inbox/session-$sessionId"),
        )
        for (inbox in ownedInboxes) {
            cleanOwnedInbox(inbox, protected)
        }

        val allowedRoots = buildList {
            for (inbox in ownedInboxes) {
                canonical(inbox)?.let(::add)
            }
            for (root in listOf(filesRoot, cacheRoot)) {
                for (dir in sharedMediaDirs) {
                    canonical(File(root, dir))?.let(::add)
                }
            }
        }

        for (raw in deletedSessionPaths) {
            for (candidate in expandAliases(raw, migratedPairs)) {
                if (candidate.path in protected) continue
                if (!candidate.isFile) continue
                if (allowedRoots.none { isStrictlyInside(candidate, it) }) continue
                candidate.delete()
            }
        }
    }

    private fun validSessionId(sessionId: String): Boolean =
        sessionId.isNotBlank() && '/' !in sessionId && '\\' !in sessionId &&
            sessionId != "." && sessionId != ".."

    private fun cleanOwnedInbox(inboxDir: File, protected: Set<String>) {
        if (!inboxDir.isDirectory) return
        val canonicalInbox = canonical(inboxDir) ?: return
        inboxDir.walkBottomUp().forEach { entry ->
            if (entry.isDirectory) {
                // Only removes empty directories so any surviving cross-referenced file stays intact.
                entry.delete()
            } else if (entry.isFile) {
                val canon = canonical(entry) ?: return@forEach
                if (isStrictlyInside(canon, canonicalInbox) && canon.path !in protected) {
                    entry.delete()
                }
            }
        }
    }

    // Surviving references may hold either the pre-migration cacheDir path or the durable filesDir path.
    private fun expandAliases(rawPath: String, migratedPairs: List<Pair<File, File>>): List<File> {
        if (rawPath.isBlank()) return emptyList()
        val seen = linkedMapOf<String, File>()
        fun record(file: File) {
            val canon = canonical(file) ?: return
            seen.putIfAbsent(canon.path, canon)
        }
        record(File(rawPath))
        val resolved = DurableMediaPaths.resolve(rawPath)
        if (resolved != rawPath) record(File(resolved))

        val initial = seen.values.toList()
        for (canon in initial) {
            for ((cacheDir, filesDir) in migratedPairs) {
                val cachePrefix = cacheDir.path.trimEnd(File.separatorChar) + File.separatorChar
                val filesPrefix = filesDir.path.trimEnd(File.separatorChar) + File.separatorChar
                if (canon.path.startsWith(cachePrefix)) {
                    record(File(filesDir, canon.path.removePrefix(cachePrefix)))
                } else if (canon.path.startsWith(filesPrefix)) {
                    record(File(cacheDir, canon.path.removePrefix(filesPrefix)))
                }
            }
        }
        return seen.values.toList()
    }

    private fun canonical(file: File): File? = runCatching { file.canonicalFile }.getOrNull()

    private fun isStrictlyInside(candidate: File, root: File): Boolean {
        val rootPath = root.path.trimEnd(File.separatorChar)
        return candidate.path.startsWith(rootPath + File.separatorChar)
    }
}
