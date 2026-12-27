package com.kaiser.rivet.shizuku

import android.annotation.SuppressLint
import androidx.annotation.Keep
import com.kaiser.rivet.runtime.ProcTree
import com.kaiser.rivet.runtime.descendants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs one shell command as the Linux UID of the Shizuku UserService. The app reaches
 * this class through Shizuku's binder, so the process never inherits Rivet's UID.
 */
@Keep
@SuppressLint("PrivateApi")
class ShizukuShellService @Keep constructor() : IShizukuShellService.Stub() {
    @Volatile private var current: Running? = null

    override fun destroy() {
        current?.cancel()
        System.exit(0)
    }

    override fun cancel() {
        current?.cancel()
    }

    override fun run(
        command: String,
        cwd: String,
        timeoutMs: Int,
        output: IShizukuShellOutput?,
    ): ShizukuShellResult {
        if (output == null) return ShizukuShellResult(-1, false, false, "start")
        val directory = File(cwd.ifBlank { DEFAULT_CWD })
        if (!directory.isDirectory) return ShizukuShellResult(-1, false, false, "cwd")
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(directory)
                .apply { environment()["TMPDIR"] = "/data/local/tmp" }
                .start()
        } catch (_: Exception) {
            return ShizukuShellResult(-1, false, false, "start")
        }
        val running = Running(process)
        current = running
        val stdout = pump(process.inputStream, isStderr = false, output, running)
        val stderr = pump(process.errorStream, isStderr = true, output, running)
        stdout.start()
        stderr.start()

        val finished = try {
            process.waitFor(timeoutMs.coerceAtLeast(1).toLong(), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            running.cancel()
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            if (!running.cancelled.get()) running.timedOut = true
            running.cancel()
        }
        if (!finished) awaitExit(process, 2_000) ?: run {
            process.destroyForcibly()
            awaitExit(process, 1_000)
        }
        stdout.join(2_000)
        stderr.join(2_000)
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        if (current === running) current = null
        return ShizukuShellResult(
            exitCode = exit,
            timedOut = running.timedOut,
            cancelled = running.cancelled.get(),
            startError = null,
        )
    }

    override fun fileList(path: String): String = fileCall {
        val file = deviceFile(path)
        if (!exists(file)) throw FileProblem("not_found", "No such file or directory.")
        if (!file.isDirectory) throw FileProblem("not_directory", "That path is not a directory.")
        val children = file.listFiles() ?: throw FileProblem("permission_denied", "Permission denied.")
        val shown = children.sortedBy { it.name.lowercase() }.take(MAX_LIST_ENTRIES)
        val entries = JSONArray()
        for (child in shown) {
            entries.put(JSONObject()
                .put("name", child.name)
                .put("path", child.absolutePath)
                .put("directory", child.isDirectory)
                .put("size", if (child.isFile) child.length() else 0L)
                .put("modified_ms", child.lastModified()))
        }
        JSONObject().put("path", file.path).put("entries", entries)
            .put("truncated", children.size > shown.size)
    }

    override fun fileStat(path: String): String = fileCall {
        val file = deviceFile(path)
        if (!exists(file)) throw FileProblem("not_found", "No such file or directory.")
        JSONObject()
            .put("path", file.path)
            .put("name", file.name)
            .put("directory", file.isDirectory)
            .put("file", file.isFile)
            .put("symlink", Files.isSymbolicLink(file.toPath()))
            .put("size", if (file.isFile) file.length() else 0L)
            .put("modified_ms", file.lastModified())
            .put("readable", file.canRead())
            .put("writable", file.canWrite())
            .put("executable", file.canExecute())
    }

    override fun fileRead(path: String, offset: Long, maxBytes: Int): String = fileCall {
        if (offset < 0 || maxBytes !in 1..MAX_READ_BYTES) {
            throw FileProblem("invalid_arguments", "offset must be non-negative and maxBytes must be 1..$MAX_READ_BYTES.")
        }
        val file = deviceFile(path)
        if (!exists(file)) throw FileProblem("not_found", "No such file or directory.")
        if (!file.isFile) throw FileProblem("is_directory", "That path is not a file.")
        val total = file.length()
        val count = minOf((total - offset).coerceAtLeast(0), maxBytes.toLong()).toInt()
        val bytes = ByteArray(count)
        RandomAccessFile(file, "r").use { access ->
            if (count > 0) {
                access.seek(offset)
                access.readFully(bytes)
            }
        }
        JSONObject()
            .put("path", file.path)
            .put("size", total)
            .put("total_size", total)
            .put("offset", offset)
            .put("bytes_read", count)
            .put("truncated", offset + count < total)
            .put("data", Base64.getEncoder().encodeToString(bytes))
    }

    override fun fileWrite(path: String, offset: Long, data: ByteArray?, append: Boolean): String = fileCall {
        if (offset < 0) throw FileProblem("invalid_arguments", "offset must be non-negative.")
        val bytes = data ?: ByteArray(0)
        if (bytes.size > MAX_WRITE_BYTES) throw FileProblem("too_large", "Write at most $MAX_WRITE_BYTES bytes per call.")
        val file = deviceFile(path)
        if (file.isDirectory) throw FileProblem("is_directory", "That path is a directory.")
        val parent = file.parentFile ?: throw FileProblem("invalid_path", "Use a path with a parent folder.")
        if (!parent.isDirectory) throw FileProblem("not_found", "The parent folder does not exist.")
        RandomAccessFile(file, "rw").use { access ->
            if (append) {
                access.seek(access.length())
            } else {
                if (offset == 0L) access.setLength(0)
                access.seek(offset)
            }
            access.write(bytes)
            JSONObject()
                .put("path", file.path)
                .put("bytes_written", bytes.size)
                .put("size", access.length())
        }
    }

    override fun fileMkdir(path: String, parents: Boolean): String = fileCall {
        val file = deviceFile(path)
        if (file.exists()) {
            if (file.isDirectory) return@fileCall JSONObject().put("path", file.path).put("created", false)
            throw FileProblem("exists", "A file already exists at that path.")
        }
        val created = if (parents) file.mkdirs() else file.mkdir()
        if (!created && !file.isDirectory) throw FileProblem("io_error", "Could not create that folder.")
        JSONObject().put("path", file.path).put("created", created)
    }

    override fun fileCopy(source: String, target: String, recursive: Boolean, overwrite: Boolean): String = fileCall {
        val src = deviceFile(source)
        val dst = deviceFile(target)
        if (!exists(src)) throw FileProblem("not_found", "No such file or directory.")
        if (samePath(src, dst)) throw FileProblem("invalid_path", "Source and target are the same.")
        if (exists(dst) && !overwrite) throw FileProblem("exists", "The target already exists.")
        if (src.isDirectory) {
            if (!recursive) throw FileProblem("is_directory", "Use recursive=true to copy a folder.")
            val srcPath = src.toPath().normalize()
            val dstPath = dst.toPath().normalize()
            if (dstPath.startsWith(srcPath)) throw FileProblem("invalid_path", "Cannot copy a folder into itself.")
            if (exists(dst)) deleteTree(dst)
            copyTree(src, dst, 0)
        } else {
            if (dst.isDirectory) throw FileProblem("is_directory", "The target is a directory.")
            val parent = dst.parentFile ?: throw FileProblem("invalid_path", "Use a path with a parent folder.")
            if (!parent.isDirectory) throw FileProblem("not_found", "The target folder does not exist.")
            if (exists(dst)) deleteTree(dst)
            copyFile(src, dst)
        }
        JSONObject().put("source", src.path).put("target", dst.path)
    }

    override fun fileMove(source: String, target: String, overwrite: Boolean): String = fileCall {
        val src = deviceFile(source)
        val dst = deviceFile(target)
        if (!exists(src)) throw FileProblem("not_found", "No such file or directory.")
        if (samePath(src, dst)) throw FileProblem("invalid_path", "Source and target are the same.")
        if (exists(dst) && !overwrite) throw FileProblem("exists", "The target already exists.")
        val parent = dst.parentFile ?: throw FileProblem("invalid_path", "Use a path with a parent folder.")
        if (!parent.isDirectory) throw FileProblem("not_found", "The target folder does not exist.")
        if (exists(dst)) deleteTree(dst)
        if (!src.renameTo(dst)) {
            if (src.isDirectory) {
                if (dst.toPath().normalize().startsWith(src.toPath().normalize())) {
                    throw FileProblem("invalid_path", "Cannot move a folder into itself.")
                }
                copyTree(src, dst, 0)
                deleteTree(src)
            } else {
                copyFile(src, dst)
                if (!src.delete()) throw FileProblem("io_error", "Copied to the target but could not remove the source.")
            }
        }
        JSONObject().put("source", src.path).put("target", dst.path)
    }

    override fun fileDelete(path: String, recursive: Boolean): String = fileCall {
        val file = deviceFile(path)
        if (protectedPath(file)) throw FileProblem("protected_path", "Refusing to delete a system or storage root.")
        if (!exists(file)) throw FileProblem("not_found", "No such file or directory.")
        if (file.isDirectory && !recursive) {
            throw FileProblem("is_directory", "Use recursive=true to delete a folder.")
        }
        if (file.isDirectory) deleteTree(file) else if (!file.delete()) {
            throw FileProblem("permission_denied", "Could not delete that file.")
        }
        JSONObject().put("path", file.path).put("deleted", true)
    }

    private inline fun fileCall(block: () -> JSONObject): String = try {
        block().put("ok", true).toString()
    } catch (e: FileProblem) {
        errorJson(e.code, e.detail)
    } catch (e: SecurityException) {
        errorJson("permission_denied", e.message ?: "Permission denied.")
    } catch (e: java.io.FileNotFoundException) {
        errorJson("not_found", e.message ?: "No such file or directory.")
    } catch (e: IOException) {
        errorJson("io_error", e.message ?: "The file operation failed.")
    } catch (e: Exception) {
        errorJson("io_error", e.message ?: "The file operation failed.")
    }

    private fun errorJson(code: String, detail: String): String =
        JSONObject().put("ok", false).put("error", code).put("detail", detail).toString()

    private fun deviceFile(raw: String): File {
        if (raw.isBlank() || raw.length > 4096 || '\u0000' in raw) {
            throw FileProblem("invalid_path", "Use an absolute device path.")
        }
        if (!raw.startsWith("/") || raw.split('/').any { it == ".." }) {
            throw FileProblem("invalid_path", "Use an absolute device path without ..")
        }
        val file = File(raw).toPath().normalize().toFile()
        if (!file.isAbsolute) throw FileProblem("invalid_path", "Use an absolute device path.")
        return file
    }

    private fun exists(file: File): Boolean =
        Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)

    private fun samePath(a: File, b: File): Boolean =
        a.toPath().normalize() == b.toPath().normalize()

    private fun protectedPath(file: File): Boolean {
        val normalized = file.toPath().normalize().toString()
        val canonical = runCatching { file.canonicalPath }.getOrDefault(normalized)
        return normalized in PROTECTED_ROOTS || canonical in PROTECTED_ROOTS
    }

    private fun copyTree(source: File, target: File, depth: Int) {
        if (depth > 128) throw FileProblem("io_error", "The folder is nested too deeply.")
        if (source.isDirectory && !Files.isSymbolicLink(source.toPath())) {
            if (target.exists() && !target.isDirectory) {
                throw FileProblem("is_directory", "The target path is not a directory.")
            }
            if (!target.exists() && !target.mkdirs() && !target.isDirectory) {
                throw FileProblem("io_error", "Could not create the target folder.")
            }
            val children = source.listFiles() ?: throw FileProblem("permission_denied", "Permission denied.")
            for (child in children) copyTree(child, File(target, child.name), depth + 1)
        } else {
            copyFile(source, target)
        }
    }

    private fun copyFile(source: File, target: File) {
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        }
    }

    private fun deleteTree(file: File) {
        if (file.isDirectory && !Files.isSymbolicLink(file.toPath())) {
            val children = file.listFiles() ?: throw FileProblem("permission_denied", "Permission denied.")
            for (child in children) deleteTree(child)
        }
        if (!file.delete() && exists(file)) throw FileProblem("permission_denied", "Could not delete ${file.path}.")
    }

    private class FileProblem(val code: String, val detail: String) : Exception(detail)

    private fun pump(
        input: InputStream,
        isStderr: Boolean,
        output: IShizukuShellOutput,
        running: Running,
    ): Thread = Thread({
        val buffer = ByteArray(16 * 1024)
        try {
            while (!running.cancelled.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                try {
                    output.onOutput(isStderr, buffer.copyOf(count))
                } catch (_: Throwable) {
                    running.cancel()
                    break
                }
            }
        } catch (_: Exception) {
            // A killed process closes its pipes; the wait path reports the outcome.
        }
    }, if (isStderr) "RivetShizukuErr" else "RivetShizukuOut").apply { isDaemon = true }

    private class Running(val process: Process) {
        val cancelled = AtomicBoolean(false)
        @Volatile var timedOut = false

        fun cancel() {
            cancelled.set(true)
            killTree(process)
        }
    }

    private companion object {
        const val DEFAULT_CWD = "/sdcard"
        const val MAX_READ_BYTES = 262_144
        const val MAX_WRITE_BYTES = 524_288
        const val MAX_LIST_ENTRIES = 500
        val PROTECTED_ROOTS = setOf(
            "/", "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0", "/storage/self/primary",
            "/data", "/data/user", "/data/user/0", "/data/media", "/system", "/vendor", "/product", "/proc", "/dev",
        )

        fun awaitExit(process: Process, millis: Long): Int? = try {
            if (process.waitFor(millis, TimeUnit.MILLISECONDS)) process.exitValue() else null
        } catch (_: Exception) {
            null
        }

        fun killTree(process: Process) {
            val pid = pidOf(process)
            if (pid != null) {
                descendants(pid, ProcTree.parents()).forEach(ProcTree::kill)
                ProcTree.kill(pid)
            }
            process.destroy()
            if (awaitExit(process, 500) == null) {
                process.destroyForcibly()
                awaitExit(process, 1_000)
            }
        }

        /** Android's Process hides its pid; this service runs without hidden-API limits. */
        fun pidOf(process: Process): Int? {
            runCatching {
                val method = process.javaClass.getMethod("pid")
                return (method.invoke(process) as Number).toInt()
            }
            var type: Class<*>? = process.javaClass
            while (type != null) {
                try {
                    val field = type.getDeclaredField("pid")
                    field.isAccessible = true
                    return (field.get(process) as Number).toInt()
                } catch (_: NoSuchFieldException) {
                    type = type.superclass
                } catch (_: Exception) {
                    return null
                }
            }
            return null
        }
    }
}
