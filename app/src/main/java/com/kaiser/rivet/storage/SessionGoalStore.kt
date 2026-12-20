package com.kaiser.rivet.storage

import android.content.Context
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.ProjectPrivateStore
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Conversation and project goals are owned by the app. */
internal class SessionGoalStore(context: Context) {
    private val app = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val preferences by lazy {
        app.getSharedPreferences("session_goals", Context.MODE_PRIVATE)
    }

    private val projectStore = ProjectPrivateStore(app)

    suspend fun loadProject(workspaceId: String?, legacy: suspend () -> GoalDocument?): GoalDocument? {
        val key = workspaceId ?: return null
        return withContext(Dispatchers.IO) {
            ProjectPrivateStore.lock.withLock {
                projectStore.readGoal(key)?.let { return@withLock it }
                legacy()?.also { goal ->
                    try {
                        projectStore.writeGoal(key, goal)
                    } catch (e: IOException) {
                        throw IOException("Could not save the project goal", e)
                    }
                }
            }
        }
    }

    suspend fun saveProject(workspaceId: String, goal: GoalDocument) = withContext(Dispatchers.IO) {
        ProjectPrivateStore.lock.withLock {
            try {
                projectStore.writeGoal(workspaceId, goal)
            } catch (e: IOException) {
                throw IOException("Could not save the project goal", e)
            }
        }
    }

    private fun decode(raw: String): GoalDocument? = try { json.decodeFromString(GoalDocument.serializer(), raw) }
        catch (_: IllegalArgumentException) { null }

    suspend fun load(sessionId: String?): GoalDocument? {
        val key = sessionId ?: return null
        val raw = preferences.getString(key, null) ?: return null
        return decode(raw)
    }

    suspend fun save(sessionId: String?, goal: GoalDocument?) {
        val key = sessionId ?: return
        withContext(Dispatchers.IO) {
            val saved = preferences.edit().apply {
                if (goal == null) remove(key)
                else putString(key, json.encodeToString(GoalDocument.serializer(), goal))
            }.commit()
            if (!saved) throw IOException("Could not save the session goal")
        }
    }
}
