package com.kaiser.rivet.runtime

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandSyncTimeoutJiTTest {
    @Test fun exitZeroWithSyncTimeoutStaysCompleted() {
        val registry = ManagedProcessRegistry()
        val id = checkNotNull(registry.registerCommand(
            command = "git clone --depth 1 https://example.invalid/repo.git .probe-clone",
            cwd = "",
            workspaceIdentity = "ws",
            projectName = "proj",
            job = CompletableDeferred<Unit>(),
            started = true,
        ))
        registry.finishCommand(id, RuntimeCommandResult(
            exitCode = 0,
            stdout = "cloned",
            stderr = "",
            cwd = "",
            sync = "failed",
            error = "sync_timeout",
        ))
        val info = registry.processes.value.single { it.id == id }
        assertEquals(ManagedProcessStatus.Completed, info.status)
    }

    @Test fun realCommandFailureStillMarksFailed() {
        val registry = ManagedProcessRegistry()
        val id = checkNotNull(registry.registerCommand(
            command = "false",
            cwd = "",
            workspaceIdentity = "ws",
            projectName = "proj",
            job = CompletableDeferred<Unit>(),
            started = true,
        ))
        registry.finishCommand(id, RuntimeCommandResult(
            exitCode = 1,
            stdout = "",
            stderr = "",
            cwd = "",
            sync = "ok",
        ))
        val info = registry.processes.value.single { it.id == id }
        assertEquals(ManagedProcessStatus.Failed, info.status)
    }
}
