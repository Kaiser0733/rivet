package com.kaiser.rivet.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneCompactionGuardTest {
    @Test fun aSecondCommitInTheSameModelCallIsRefused() {
        val guard = OneCompactionGuard()
        assertTrue(guard.tryCommit())
        assertFalse("the same call must not commit a second projection", guard.tryCommit())
        guard.reset()
        assertTrue(guard.tryCommit())
    }
}
