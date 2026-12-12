package com.kaiser.rivet.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinPipJiTTest {
    @Test fun pipAndCurlGetTheSameRealBundleWithoutInheritingTrustExceptions() {
        val settings = pythonEnvironment(listOf("PIP_TRUSTED_HOST=old", "PIP_CERT=stale",
            "REQUESTS_CA_BUNDLE=stale", "SSL_CERT_FILE=stale", "PIP_INDEX_URL=untrusted"),
            File("/python"), File("/tmp"), File("/cert.pem"))
        for (name in listOf("SSL_CERT_FILE", "PIP_CERT", "CURL_CA_BUNDLE")) {
            assertEquals(listOf("$name=/cert.pem"), settings.filter { it.startsWith("$name=") })
        }
        assertTrue("PIP_CONFIG_FILE=/dev/null" in settings)
        assertTrue("PIP_DISABLE_PIP_VERSION_CHECK=1" in settings)
        assertFalse(settings.any { "stale" in it || "TRUSTED_HOST" in it || "PIP_INDEX_URL" in it })
    }

    @Test fun missingBundleDoesNotPassADirectoryAsACertificateFile() {
        val settings = pythonEnvironment(emptyList(), File("/python"), File("/tmp"))
        assertTrue("SSL_CERT_DIR=/system/etc/security/cacerts" in settings)
        assertFalse(settings.any { it.startsWith("SSL_CERT_FILE=") || it.startsWith("PIP_CERT=") })
    }
}
