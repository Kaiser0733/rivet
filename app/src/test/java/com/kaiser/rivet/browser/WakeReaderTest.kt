package com.kaiser.rivet.browser

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Test

class WakeReaderTest {
    @Test fun rejectPrivateDestinationsAndSensitiveHopsBeforeAnyNetworkAccess() {
        for (address in listOf("localhost", "127.0.0.1", "10.0.0.1", "example.org:8443",
                "a@b.co", "example.org/login", "example.org/?token=test", "example.org/callback",
                "[::1]", "dev.local", "example.org/#key=test")) {
            assertFalse(address, WakeReader.allowed("https://$address"))
        }
        for (address in listOf("127.0.0.1", "10.0.0.1", "172.19.0.1", "192.168.1.2",
                "100.64.2.3", "169.254.0.3", "0.0.0.0", "::1", "fe80::1", "fc00::1")) {
            assertFalse(address, WakeReader.publicAddress(InetAddress.getByName(address)))
        }
    }
}
