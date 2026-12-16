package com.kaiser.rivet.agent

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActionDataEpochStoreTest {
    @get:Rule val files = TemporaryFolder()

    private val project = ActionDataBinding("content://fixture/project", "project-1", read = true, write = true)
    private val photos = ActionDataBinding("content://fixture/photos", "photos-1", read = true, write = false)
    private val clips = ActionDataBinding("content://fixture/clips", "clips-1", read = true, write = true)
    private fun scope(vararg folders: ActionDataBinding) = ActionDataScope.capture(project, folders.toList())

    @Test fun reopenedConversationCannotReplaceItsAdmittedFolderScope() = runTest {
        val root = files.newFolder()
        val first = ActionDataEpochStore(root)
        assertEquals(ActionDataEpochAdmission.Live, first.admit("fixture-chat", scope(photos, clips), safeToPin = true))

        val reopened = ActionDataEpochStore(root)
        assertEquals(ActionDataEpochAdmission.Live, reopened.admit("fixture-chat", scope(clips, photos), safeToPin = false))
        assertEquals(ActionDataEpochAdmission.Changed, reopened.admit("fixture-chat", scope(clips), safeToPin = true))
        val reissued = ActionDataBinding("content://fixture/photos", "photos-2", read = true, write = false)
        assertEquals(ActionDataEpochAdmission.Changed, reopened.admit("fixture-chat", scope(reissued, clips), safeToPin = false))
        val downgraded = ActionDataBinding("content://fixture/clips", "clips-1", read = true, write = false)
        assertEquals(ActionDataEpochAdmission.Changed, reopened.admit("fixture-chat", scope(photos, downgraded), safeToPin = false))
        val unbound = ActionDataScope.capture(null, listOf(clips, photos))
        assertEquals(ActionDataEpochAdmission.Changed, reopened.admit("fixture-chat", unbound, safeToPin = false))
        val serialized = root.listFiles()!!.single().readText()
        assertFalse(serialized.contains("fixture"))
        assertFalse(serialized.contains("photos-1"))
    }

    @Test fun unknownHistoryCannotMintAPinAndCorruptionIsNotAbsence() = runTest {
        val root = files.newFolder()
        val store = ActionDataEpochStore(root)
        assertEquals(ActionDataEpochAdmission.Unproven, store.admit("old", scope(photos), safeToPin = false))
        assertEquals(0, root.listFiles()!!.size)
        assertEquals(ActionDataEpochAdmission.Live, store.admit("fresh", scope(photos), safeToPin = true))
        root.listFiles()!!.single().writeText("corrupt")
        assertEquals(ActionDataEpochAdmission.Unavailable, store.admit("fresh", scope(photos), safeToPin = true))
        assertEquals("corrupt", root.listFiles()!!.single().readText())

        val blocked = ActionDataEpochStore(File(files.newFile(), "not-a-folder"))
        assertEquals(ActionDataEpochAdmission.Unavailable, blocked.admit("fresh", scope(), safeToPin = true))
    }

    @Test fun concurrentCreationPinsOneScopeUntilExplicitCleanup() = runTest {
        val root = files.newFolder()
        val first = ActionDataEpochStore(root)
        val second = ActionDataEpochStore(root)
        val pair = listOf(
            async { first.admit("fixture", scope(photos), safeToPin = true) },
            async { second.admit("fixture", scope(clips), safeToPin = true) },
        ).map { it.await() }
        assertEquals(setOf(ActionDataEpochAdmission.Live, ActionDataEpochAdmission.Changed), pair.toSet())
        second.delete("fixture")
        assertEquals(ActionDataEpochAdmission.Unproven, first.admit("fixture", scope(clips), safeToPin = false))
        assertEquals(ActionDataEpochAdmission.Live, first.admit("fixture", scope(clips), safeToPin = true))
    }
}
