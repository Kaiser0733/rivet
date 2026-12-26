package com.kaiser.rivet.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellUserDirectoryTest {
    @Test
    fun cwdValidationKeepsTraversalAndBlankSegmentsOut() {
        assertTrue(ShellUserDirectory.validCwd(""))
        assertTrue(ShellUserDirectory.validCwd("/"))
        assertTrue(ShellUserDirectory.validCwd("/sdcard/Android/data/com.mojang.minecraftpe"))
        assertTrue(ShellUserDirectory.validCwd("Android/data"))
        assertFalse(ShellUserDirectory.validCwd("/sdcard/../data"))
        assertFalse(ShellUserDirectory.validCwd("../Android"))
        assertFalse(ShellUserDirectory.validCwd("Android//data"))
        assertFalse(ShellUserDirectory.validCwd("/sdcard/"))
        assertFalse(ShellUserDirectory.validCwd("/sdcard/\u0000"))
    }

    @Test
    fun resolveUsesProjectFolderOrSharedStorageAndKeepsAbsoluteDevicePaths() {
        val project = File("/storage/emulated/0/Projects/game")
        val shared = File("/storage/emulated/0")
        assertEquals(project, ShellUserDirectory.resolve("", project, shared))
        assertEquals(shared, ShellUserDirectory.resolve("", null, shared))
        assertEquals(File(project, "src"), ShellUserDirectory.resolve("src", project, shared))
        assertNull(ShellUserDirectory.resolve("src", null, shared))
        assertEquals(File("/sdcard/Android/data/com.mojang.minecraftpe"),
            ShellUserDirectory.resolve("/sdcard/Android/data/com.mojang.minecraftpe", project, shared))
        assertNull(ShellUserDirectory.resolve("", null, null))
    }
}
