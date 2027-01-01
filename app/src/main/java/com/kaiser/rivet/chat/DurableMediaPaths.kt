package com.kaiser.rivet.chat

import android.content.Context
import java.io.File

/**
 * Conversation attachments must outlive Android's cache directory: a vanished image
 * rewrites the earlier wire message and breaks the provider's cached prefix.
 */
internal object DurableMediaPaths {
    private val directories = listOf("shared-in", "video-input", "project-vision")
    @Volatile private var legacyRoot: String? = null
    @Volatile private var durableRoot: String? = null
    @Volatile private var migratedFor: String? = null

    fun configure(context: Context) {
        val cache = context.cacheDir.absolutePath.trimEnd('/')
        val files = context.filesDir.absolutePath.trimEnd('/')
        legacyRoot = cache
        durableRoot = files
        synchronized(this) {
            if (migratedFor == files) return
            migratedFor = files
            runCatching {
                for (name in directories) moveDirectory(File(context.cacheDir, name), File(context.filesDir, name))
            }
        }
    }

    fun resolve(path: String): String {
        val legacy = legacyRoot ?: return path
        val durable = durableRoot ?: return path
        if (!path.startsWith(legacy + "/")) return path
        if (File(path).isFile) return path
        val migrated = durable + path.removePrefix(legacy)
        return if (File(migrated).isFile) migrated else path
    }

    fun isFile(path: String): Boolean = File(resolve(path)).isFile

    private fun moveDirectory(source: File, destination: File) {
        if (!source.exists()) return
        if (!destination.exists() && source.renameTo(destination)) return
        source.walkBottomUp().forEach { entry ->
            if (entry.isDirectory) {
                entry.delete()
            } else {
                val relative = entry.relativeTo(source).path
                val target = File(destination, relative)
                if (!target.exists()) {
                    target.parentFile?.mkdirs()
                    if (!entry.renameTo(target)) entry.copyTo(target, overwrite = false)
                }
                entry.delete()
            }
        }
        source.deleteRecursively()
    }
}
