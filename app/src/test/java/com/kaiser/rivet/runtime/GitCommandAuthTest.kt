package com.kaiser.rivet.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitCommandAuthTest {
    @get:Rule val temp = TemporaryFolder()
    private val credential = File("/data/app/files/toolchain/git-credentials")

    @Test fun updatesAStaleGhHelperPathAfterAnAppUpdate() {
        val home = temp.newFolder("home")
        val gh = File(home, "toolchain/bin/gh").apply { parentFile.mkdirs(); writeText("#!/bin/sh\n") }
        val config = File(home, ".gitconfig")
        config.writeText("""[user]
	name = Kaiser
[credential "https://github.com"]
	helper =
	helper = !/data/app/~~old-hash==/com.kaiser.rivet-1/lib/arm64/librivet_gh.so auth git-credential
""")
        assertTrue(GitCredentialHelper.refresh(home, gh))
        val updated = config.readText()
        assertTrue(updated, "helper = !${gh.absolutePath} auth git-credential" in updated)
        assertFalse(updated, "old-hash" in updated)
        assertTrue(updated, "name = Kaiser" in updated)
        assertFalse("a second pass has nothing to rewrite", GitCredentialHelper.refresh(home, gh))
    }

    @Test fun ignoresGitconfigsWithoutAStaleHelper() {
        val home = temp.newFolder("clean-home")
        val gh = File(home, "toolchain/bin/gh").apply { parentFile.mkdirs(); writeText("#!/bin/sh\n") }
        val config = File(home, ".gitconfig")
        config.writeText("[credential \"https://github.com\"]\n\thelper = !/usr/bin/gh auth git-credential\n")
        assertFalse(GitCredentialHelper.refresh(home, gh))
        assertEquals("[credential \"https://github.com\"]\n\thelper = !/usr/bin/gh auth git-credential\n",
            config.readText())
    }

    @Test fun ordinaryCommandsKeepTheSharedEnvironmentUntouched() {
        assertEquals("env", GitCommandAuth.authenticated("env", credential))
        assertFalse(GitCommandAuth.needsAuth("env"))
        assertEquals("git status", GitCommandAuth.authenticated("git status", credential))
        assertFalse(GitCommandAuth.needsAuth("git status"))
    }

    @Test fun networkGitCommandsGetAPerCommandHelperButNoEnvironmentEntry() {
        val command = GitCommandAuth.authenticated("git push origin main", credential)
        assertTrue(command.startsWith("git -c credential.helper='store --file=${credential.absolutePath}' "))
        assertTrue(command.endsWith("push origin main"))
        assertTrue(GitCommandAuth.needsAuth("git -C project push"))
        assertTrue(GitCommandAuth.needsAuth("git fetch origin"))
    }
}
