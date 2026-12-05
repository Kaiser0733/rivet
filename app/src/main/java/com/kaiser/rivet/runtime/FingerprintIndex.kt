package com.kaiser.rivet.runtime

import android.os.Build
import android.system.Os
import com.kaiser.rivet.workspace.WorkspaceEntry
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class IndexedFingerprint(val stamp: String, val size: Long, val sha256: String)

internal class FingerprintIndex(private val file: File) {
    private var saved: Map<String, IndexedFingerprint>? = null

    inner class Scan {
        private val previous = saved ?: runCatching {
            Json.decodeFromString<Map<String, IndexedFingerprint>>(file.readText())
        }.getOrDefault(emptyMap())
        private val next = HashMap<String, IndexedFingerprint>()
        var reads = 0
            private set

        fun cached(path: String, stamp: String?): IndexedFingerprint? {
            val hit = previous[path]?.takeIf { stamp != null && it.stamp == stamp } ?: return null
            next[path] = hit
            return hit
        }

        fun record(path: String, stamp: String?, size: Long, sha256: String) {
            reads++
            if (stamp != null) next[path] = IndexedFingerprint(stamp, size, sha256)
        }

        fun finish(complete: Boolean = true) {
            val result = if (complete) next else previous + next
            saved = result
            if (previous == result) return
            val staging = File(file.parentFile, ".${file.name}.next")
            runCatching {
                file.parentFile?.mkdirs()
                staging.writeText(Json.encodeToString(result.toMap()))
                Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    fun scan() = Scan()
}

internal fun WorkspaceEntry.fingerprintStamp(): String? {
    val modified = modifiedTime?.takeIf { it > 0 } ?: return null
    val length = size?.takeIf { it >= 0 } ?: return null
    return "$documentId:$modified:$length"
}

internal fun localFingerprintStamp(path: Path): String? {
    val unix = if (System.getProperty("java.vm.name") == "Dalvik") null else runCatching {
        Files.readAttributes(path, "unix:dev,ino,size,lastModifiedTime,ctime", LinkOption.NOFOLLOW_LINKS)
    }.getOrNull()
    if (unix?.get("ctime") != null) {
        return listOf("dev", "ino", "size", "lastModifiedTime", "ctime").joinToString(":") { unix[it].toString() }
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
    return runCatching {
        val stat = Os.lstat(path.toString())
        "${stat.st_dev}:${stat.st_ino}:${stat.st_size}:${stat.st_mtim.tv_sec}:${stat.st_mtim.tv_nsec}:" +
            "${stat.st_ctim.tv_sec}:${stat.st_ctim.tv_nsec}"
    }.getOrNull()
}

internal fun FingerprintIndex.Scan.fingerprintLocal(
    root: File,
    relative: String,
    buffer: ByteArray,
    checkActive: () -> Unit,
): CheckpointEntry {
    val file = File(root, relative)
    val stamp = localFingerprintStamp(file.toPath())
    cached(relative, stamp)?.let { return CheckpointEntry(false, it.size, it.sha256) }
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    FileInputStream(file).use { input ->
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            size += count
        }
    }
    val hash = digest.digest().fingerprintHex()
    record(relative, stamp?.takeIf { localFingerprintStamp(file.toPath()) == it }, size, hash)
    return CheckpointEntry(false, size, hash)
}

internal fun ByteArray.fingerprintHex(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (byte in this@fingerprintHex) {
        val value = byte.toInt() and 255
        append(digits[value ushr 4])
        append(digits[value and 15])
    }
}

internal fun isRuntimeScratchPath(relative: String): Boolean =
    relative == ".rivet-termux" || relative.startsWith(".rivet-termux/") ||
        relative.endsWith("/.rivet-termux") || "/.rivet-termux/" in relative

internal inline fun <T> checkpointPhase(phase: String, work: () -> T): T {
    val started = System.nanoTime()
    try {
        return work()
    } finally {
        checkpointTiming(phase, started)
    }
}

internal fun checkpointTiming(phase: String, started: Long, reads: Int? = null) {
    val elapsed = (System.nanoTime() - started) / 1_000_000
    runCatching { android.util.Log.d("RivetCheckpoint", "$phase elapsed_ms=$elapsed" +
        (reads?.let { " content_reads=$it" } ?: "")) }
}
