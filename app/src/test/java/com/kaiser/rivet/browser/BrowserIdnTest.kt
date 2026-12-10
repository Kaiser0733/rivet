package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserIdnTest {
    @Test fun internationalAddressesEncodeOnlyTheHost() {
        val addresses = mapOf(
            "bücher.de" to "https://xn--bcher-kva.de",
            "bücher.de:8443/a%2Fb?q=x%2By#part" to "https://xn--bcher-kva.de:8443/a%2Fb?q=x%2By#part",
            "例え。テスト/" to "https://xn--r8jz45g.xn--zckzah/",
            "HTTPS://bücher.de/A%2Fb?q=x%2By" to "HTTPS://xn--bcher-kva.de/A%2Fb?q=x%2By",
        )
        repeat(2) {
            for ((input, expected) in addresses) {
                assertEquals(input, expected, BrowserUrlPolicy.normalize(input))
                assertEquals(expected, BrowserUrlPolicy.normalize(expected))
            }
        }
    }

    @Test fun sharpSDoesNotNavigateToADifferentDomain() {
        assertEquals("https://xn--fa-hia.de", BrowserUrlPolicy.normalize("faß.de"))
        assertEquals("https://fass.de", BrowserUrlPolicy.normalize("fass.de"))
    }

    @Test fun malformedInternationalAddressesAreNotSearched() {
        for (address in listOf("bücher.de/private note", "-bücher.de", "bücher.de:bad/secret")) {
            repeat(2) { assertThrows(BrowserFailure::class.java) { BrowserUrlPolicy.normalize(address) } }
        }
    }
}
