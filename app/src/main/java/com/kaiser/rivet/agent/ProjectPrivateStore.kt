package com.kaiser.rivet.agent

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Project memory and goal files live under filesDir, keyed by the stable SAF tree URI. */
internal class ProjectPrivateStore(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, ROOT_DIR)
    private val legacyGoals = app.getSharedPreferences("project_goals", Context.MODE_PRIVATE)
    private val lessonSettings = app.getSharedPreferences("project_lessons", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun memoryFile(workspaceId: String): File = File(File(root, key(workspaceId)), "memory.md")
    fun goalFile(workspaceId: String): File = File(File(root, key(workspaceId)), "goal.json")
    fun lessonsFile(workspaceId: String): File = File(File(root, key(workspaceId)), "lessons.json")
    internal fun workspaceStorageKey(workspaceId: String): String = key(workspaceId)

    fun lessonsEnabled(workspaceId: String): Boolean =
        lessonSettings.getBoolean("enabled-${key(workspaceId)}", false)

    suspend fun setLessonsEnabled(workspaceId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        if (!lessonSettings.edit().putBoolean("enabled-${key(workspaceId)}", enabled).commit()) {
            throw IOException("Could not save the lessons setting")
        }
    }

    suspend fun readMemory(workspaceId: String): String? = withContext(Dispatchers.IO) {
        val file = memoryFile(workspaceId)
        if (!file.exists()) null else file.readText()
    }

    suspend fun writeMemory(workspaceId: String, markdown: String) = withContext(Dispatchers.IO) {
        writeVerified(memoryFile(workspaceId), markdown.toByteArray())
    }

    suspend fun readLessons(workspaceId: String): String? = withContext(Dispatchers.IO) {
        val file = lessonsFile(workspaceId)
        if (!file.exists()) null else file.readText()
    }

    suspend fun writeLessons(workspaceId: String, text: String) = withContext(Dispatchers.IO) {
        writeVerified(lessonsFile(workspaceId), text.toByteArray())
    }

    suspend fun readGoal(workspaceId: String): GoalDocument? = withContext(Dispatchers.IO) {
        migrateLegacyPrefGoal(workspaceId)
        val file = goalFile(workspaceId)
        if (!file.exists()) null else decodeGoal(file.readText())
    }

    suspend fun writeGoal(workspaceId: String, goal: GoalDocument?) = withContext(Dispatchers.IO) {
        if (goal == null) {
            val file = goalFile(workspaceId)
            if (file.exists() && !file.delete()) throw IOException("Could not delete the project goal")
        } else {
            val encoded = json.encodeToString(GoalDocument.serializer(), goal)
            writeVerified(goalFile(workspaceId), encoded.toByteArray())
        }
        legacyGoals.edit().remove(workspaceId).apply()
    }

    private fun migrateLegacyPrefGoal(workspaceId: String) {
        val file = goalFile(workspaceId)
        val old = legacyGoals.getString(workspaceId, null)
        if (file.exists()) {
            val stored = decodeGoal(file.readText())
            if (stored != null) {
                if (old != null) legacyGoals.edit().remove(workspaceId).apply()
            } else if (old != null) {
                val recovered = decodeGoal(old)
                if (recovered != null) {
                    writeVerified(file, json.encodeToString(GoalDocument.serializer(), recovered).toByteArray())
                    legacyGoals.edit().remove(workspaceId).apply()
                }
            }
            return
        }
        if (old == null) return
        val recovered = decodeGoal(old) ?: return
        writeVerified(file, json.encodeToString(GoalDocument.serializer(), recovered).toByteArray())
        legacyGoals.edit().remove(workspaceId).apply()
    }

    private fun decodeGoal(raw: String): GoalDocument? = try {
        json.decodeFromString(GoalDocument.serializer(), raw)
    } catch (_: IllegalArgumentException) { null }

    private fun key(workspaceId: String): String {
        val canonical = try {
            val uri = URI(workspaceId)
            val rawPath = uri.rawPath.orEmpty()
            val id = rawPath.removePrefix("/tree/")
            if (uri.scheme == "content" && uri.rawAuthority != null && rawPath.startsWith("/tree/") &&
                id.isNotEmpty() && '/' !in id) {
                "content://${uri.rawAuthority}${uri.path}"
            } else workspaceId
        } catch (_: Exception) { workspaceId }
        return MessageDigest.getInstance("SHA-256").digest("rivet-workspace-state-v1\n$canonical".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun writeVerified(target: File, bytes: ByteArray) {
        val dir = target.parentFile ?: throw IOException("Could not locate app storage")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create app storage")
        val temp = File(dir, target.name + ".tmp-" + UUID.randomUUID())
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!temp.readBytes().contentEquals(bytes)) throw IOException("App storage write did not verify")
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                if (target.exists() && !target.delete()) throw IOException("Could not replace app storage file")
                if (!temp.renameTo(target)) throw IOException("Could not replace app storage file")
            }
            if (!target.readBytes().contentEquals(bytes)) throw IOException("App storage write did not verify")
        } finally {
            temp.delete()
        }
    }

    companion object {
        private const val ROOT_DIR = "project-state"
        val lock = Mutex()
    }
}
