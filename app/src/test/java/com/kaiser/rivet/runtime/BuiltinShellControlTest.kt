package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BuiltinShellControlTest {
    @Test fun scopeReusesOnlyMatchingOwnerProjectGrantRouteAndMode() {
        val sessions = ShellSessions()
        val route = ComposerRoutePin("provider", "model", "pin")
        fun shell(owner: String = "one", folder: String = "root", grant: String = "stamp",
                  pin: ComposerRoutePin = route, mode: AutonomyMode = AutonomyMode.Ask) =
            sessions.bind(owner, folder, grant, pin, mode)
        val first = shell()
        assertNotSame(first, shell(owner = "two"))
        assertSame(first, shell())
        assertNotSame(first, shell(folder = "other"))
        assertNotSame(first, shell())
        assertNotSame(shell(), shell(grant = "new"))
        assertNotSame(shell(), shell(pin = route.copy(modelId = "other")))
        assertNotSame(shell(), shell(pin = route.copy(transportFingerprint = "new")))
        assertNotSame(shell(), shell(mode = AutonomyMode.Yolo))
        val last = shell()
        sessions.forget("one")
        assertNotSame(last, shell())
    }

    @Test fun systemCurlReplacesAnOldFarmLinkAndWrongAbiPublishesNothing() {
        val binary = File("/native/librivetfetch.so")
        val old = downloadTargets(binary, systemCurl = false)
        val upgraded = downloadTargets(binary, systemCurl = true)
        assertEquals(setOf("curl", "wget"), old.keys)
        assertEquals(mapOf("wget" to binary.path), upgraded)
        assertEquals(listOf("curl"), planLinks(upgraded, old).remove)
        assertTrue(downloadTargets(null, systemCurl = false).isEmpty())
    }
}
