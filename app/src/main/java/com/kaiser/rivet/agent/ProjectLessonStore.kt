package com.kaiser.rivet.agent

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.withLock

internal sealed interface LessonStoreRead {
    data object Missing : LessonStoreRead
    data class Loaded(val store: LessonStore) : LessonStoreRead
    data object Corrupt : LessonStoreRead
}

internal class ProjectLessonStore(context: Context) {
    private val privateStore = ProjectPrivateStore(context.applicationContext)

    fun enabled(workspaceId: String): Boolean = privateStore.lessonsEnabled(workspaceId)

    suspend fun setEnabled(workspaceId: String, enabled: Boolean) =
        privateStore.setLessonsEnabled(workspaceId, enabled)

    fun file(workspaceId: String): File = privateStore.lessonsFile(workspaceId)
    fun storageKey(workspaceId: String): String = privateStore.workspaceStorageKey(workspaceId)

    suspend fun read(workspaceId: String): LessonStoreRead {
        val raw = privateStore.readLessons(workspaceId) ?: return LessonStoreRead.Missing
        val key = privateStore.workspaceStorageKey(workspaceId)
        val store = try {
            ProjectLessons.json.decodeFromString(LessonStore.serializer(), raw)
        } catch (_: IllegalArgumentException) {
            return LessonStoreRead.Corrupt
        }
        if (!valid(store, key)) return LessonStoreRead.Corrupt
        return LessonStoreRead.Loaded(store)
    }

    suspend fun readOrEmpty(workspaceId: String): LessonStore? = when (val result = read(workspaceId)) {
        LessonStoreRead.Missing -> ProjectLessons.emptyStore(privateStore.workspaceStorageKey(workspaceId))
        is LessonStoreRead.Loaded -> result.store
        LessonStoreRead.Corrupt -> null
    }

    suspend fun write(workspaceId: String, store: LessonStore): LessonStore {
        val key = privateStore.workspaceStorageKey(workspaceId)
        require(store.version == ProjectLessons.VERSION && store.workspaceKey == key) { "Invalid lesson store" }
        require(valid(store, key)) { "Invalid lesson store" }
        val encoded = ProjectLessons.json.encodeToString(LessonStore.serializer(), store)
        privateStore.writeLessons(workspaceId, encoded)
        val back = read(workspaceId)
        if (back !is LessonStoreRead.Loaded || back.store != store) {
            throw IOException("App storage write did not verify")
        }
        return back.store
    }

    suspend fun saveProposal(workspaceId: String, proposal: LessonProposal, now: Long): LessonStore =
        ProjectPrivateStore.lock.withLock {
            val current = readOrEmpty(workspaceId) ?: throw IOException("Saved lessons could not be read")
            write(workspaceId, ProjectLessons.applyProposal(current, proposal, now))
        }

    private fun valid(store: LessonStore, key: String): Boolean {
        if (store.version != ProjectLessons.VERSION || store.workspaceKey != key || store.revision < 0) return false
        if (store.lessons.map { it.id }.toSet().size != store.lessons.size) return false
        return store.lessons.all { lesson ->
            lesson.workspaceKey == key && lesson.id.isNotBlank() && lesson.cue.isNotBlank() &&
                lesson.rule.isNotBlank() && lesson.confidence.reason.isNotBlank() &&
                (lesson.source != LessonSource.Consolidated || lesson.evidence.isNotEmpty()) &&
                lesson.evidence.all { it.sessionId.isNotBlank() && it.eventId > 0 && it.quote.isNotBlank() }
        }
    }
}
