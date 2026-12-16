package com.kaiser.rivet.workspace

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class WorkspaceTextTest {
    @Test fun readsStrictUtf8AndHashesOriginalBytes() {
        val bytes = "hello λ\r\n".toByteArray()
        val snapshot = WorkspaceText.snapshot(WorkspacePath.parse("a.kt"), bytes, 42L)
        assertEquals("hello λ\r\n", snapshot.text)
        assertEquals(bytes.size.toLong(), snapshot.size)
        assertEquals(42L, snapshot.modifiedTime)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", WorkspaceText.sha256(byteArrayOf()))
    }
    @Test fun knownBinaryMimeTypesAreRejectedButSourceFormatsRemainReadable() {
        assertTrue(WorkspaceText.isBinaryMime("application/pdf"))
        assertTrue(WorkspaceText.isBinaryMime("image/png"))
        assertFalse(WorkspaceText.isBinaryMime("image/svg+xml"))
        assertFalse(WorkspaceText.isBinaryMime("application/json"))
        assertFalse(WorkspaceText.isBinaryMime("application/octet-stream"))
    }
    @Test fun binaryAndMalformedUtf8AreRejected() {
        listOf(byteArrayOf(0, 2, 3), byteArrayOf(0xc3.toByte(), 0x28), byteArrayOf(1, 2)).forEach {
            assertEquals(WorkspaceFailure.Reason.BINARY, assertThrows(WorkspaceFailure::class.java) {
                WorkspaceText.decode(it)
            }.reason)
        }
    }
    private fun stream(size: Int) = object : InputStream() {
        var remaining = size
        override fun read(): Int = if (remaining-- > 0) 'x'.code else -1
    }
    @Test fun sizeIsBoundedEvenWithoutProviderMetadata() {
        val limit = 16 * 1024 * 1024
        assertEquals(limit, WorkspaceText.MAX_BYTES)
        assertEquals(limit, WorkspaceText.readBounded(stream(limit)).size)
    }
    @Test fun oversizedStreamStopsOnTheFirstExcessByte() {
        val input = stream(WorkspaceText.MAX_BYTES + 2)
        assertEquals(WorkspaceFailure.Reason.TOO_LARGE, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.readBounded(input)
        }.reason)
        assertEquals('x'.code, input.read())
        assertEquals(-1, input.read())
    }
    @Test fun shortReadsCrossSegmentsWithoutChangingBytes() {
        val data = ByteArray(32_771) { it.toByte() }
        val input = object : ByteArrayInputStream(data) {
            override fun read(bytes: ByteArray, off: Int, len: Int) = super.read(bytes, off, minOf(len, 37))
        }
        assertArrayEquals(data, WorkspaceText.readBounded(input, data.size))
    }
    @Test fun boundedReadDoesNotPadShortInputsOrReadPastItsProbe() {
        assertArrayEquals(byteArrayOf(), WorkspaceText.readBounded("".byteInputStream(), 0))
        assertArrayEquals("ab".toByteArray(), WorkspaceText.readBounded("ab".byteInputStream(), 5))
        val input = "abc".byteInputStream()
        assertEquals(WorkspaceFailure.Reason.TOO_LARGE, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.readBounded(input, 1)
        }.reason)
        assertEquals('c'.code, input.read())
    }
    @Test fun cancelledReadStopsBeforeTouchingTheProvider() {
        val input = "abc".byteInputStream()
        assertThrows(InterruptedException::class.java) {
            WorkspaceText.readBounded(input) { throw InterruptedException() }
        }
        assertEquals('a'.code, input.read())
    }
    @Test fun currentBytesMustMatchExpectedHash() {
        assertThrows(WorkspaceFailure::class.java) { WorkspaceText.requireHash("new".toByteArray(), WorkspaceText.sha256("old".toByteArray())) }
        WorkspaceText.requireHash("old".toByteArray(), WorkspaceText.sha256("old".toByteArray()))
    }
    @Test fun exactPatchReturnsCompleteReplacement() {
        assertEquals("one TWO three!", WorkspaceText.patch("one two three", listOf(TextEdit("two", "TWO"), TextEdit("three", "three!"))))
    }
    @Test fun laterPatchEditsObserveEarlierEdits() {
        assertEquals("Qbc", WorkspaceText.patch("abc", listOf(TextEdit("a", "Z"), TextEdit("Z", "Q"))))
    }
    @Test fun absentAndAmbiguousMatchesFail() {
        listOf("missing", "a").forEach { old ->
            assertThrows(WorkspaceFailure::class.java) { WorkspaceText.patch("a a", listOf(TextEdit(old, "b"))) }
        }
        assertThrows(WorkspaceFailure::class.java) { WorkspaceText.patch("aaa", listOf(TextEdit("aa", "b"))) }
        assertThrows(WorkspaceFailure::class.java) { WorkspaceText.patch("abc", listOf(TextEdit("", "b"))) }
    }
    @Test fun multiEditFailureNeverCallsWriter() {
        var wrote = false
        assertThrows(WorkspaceFailure::class.java) {
            val complete = WorkspaceText.patch("abc", listOf(TextEdit("a", "A"), TextEdit("missing", "B")))
            wrote = true
            assertEquals("Abc", complete)
        }
        assertFalse(wrote)
    }
    @Test fun encodingPreservesSupplementaryCharactersAndRejectsBinary() {
        assertArrayEquals(byteArrayOf(), WorkspaceText.encode(""))
        val text = "aλ中\uD834\uDD1E"
        assertArrayEquals(text.toByteArray(), WorkspaceText.encode(text))
        assertEquals(WorkspaceFailure.Reason.BINARY, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.encode("a\u0000b")
        }.reason)
    }
    @Test fun malformedUtf16CannotBeSilentlyReplacedDuringSave() {
        assertEquals(WorkspaceFailure.Reason.BINARY, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.encode("\uD800")
        }.reason)
    }
    @Test fun malformedUtf16IsStillBinaryWhenTheEncodingWouldOverflow() {
        val text = "中".repeat(WorkspaceText.MAX_BYTES / 3 + 1) + "\uD800"
        assertEquals(WorkspaceFailure.Reason.BINARY, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.encode(text)
        }.reason)
    }
    @Test fun multibyteWriteAtTheLimitIsAccepted() {
        val text = "é".repeat(WorkspaceText.MAX_BYTES / 2)
        val encoded = WorkspaceText.encode(text)
        assertEquals(WorkspaceText.MAX_BYTES, encoded.size)
        assertEquals(0xc3.toByte(), encoded[0])
        assertEquals(0xa9.toByte(), encoded.last())
    }
    @Test fun encodedWritesCannotExceedLimit() {
        val text = "é".repeat(WorkspaceText.MAX_BYTES / 2) + "x"
        assertEquals(WorkspaceFailure.Reason.TOO_LARGE, assertThrows(WorkspaceFailure::class.java) {
            WorkspaceText.encode(text)
        }.reason)
    }
}
