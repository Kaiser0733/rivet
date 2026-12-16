package com.kaiser.rivet.browser.companion.semantics.guest

import com.kaiser.rivet.browser.companion.semantics.guest.GuestField.Role
import com.kaiser.rivet.browser.companion.semantics.guest.VisibleField.State
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SemanticSnapshotTest {
    @Test fun fullUsesReviewedRowsAndNoAuthorityMetadata() = with(GuestFixture()) {
        val result = render()
        assertEquals(
            listOf("full " + result.key.display + " 1", "1\t0\tHEADING\tSHOWN\tपरिणाम", "2\t1\tBUTTON\tSHOWN\tNext"),
            result.text.lines()
        )
        val hidden = listOf(channel, task.session, task.run, task.route, page.tab, page.document,
            page.scope, lease.token, lease.row.document, lease.row.handle)
        assertTrue(hidden.none { it.toString() in result.text })
        assertFalse(result.toString().contains("परिणाम"))
        assertFalse(result.text.contains("Round 2"))
        assertFalse(port.readRow(result.key, 3, task, exports::add))
    }

    @Test fun noOpCompactChangeRemovalAndOrdering() = with(GuestFixture()) {
        val first = render()
        assertEquals("delta 1 1", render(first.key).text)
        live = view(revision = 2)
        val changed = arrayOf(rows[0], VisibleField(button, State.DISABLED), VisibleField(caption, State.SHOWN))
        val second = render(first.key, changed)
        assertEquals("delta 1 2\n2\t1\tBUTTON\tDISABLED\tNext\n3\t2\tTEXT\tSHOWN\tRound 2", second.text)
        live = view(revision = 3)
        val third = render(second.key, arrayOf(changed[2], changed[1]))
        assertEquals("delta 2 3\n-1\n3\t0\tTEXT\tSHOWN\tRound 2", third.text)
        live = view(revision = 4)
        assertEquals("delta 3 4\n-2\n-3", render(third.key, emptyArray()).text)
    }

    @Test fun onlyCurrentVisibleRowInCurrentTaskIsReadable() = with(GuestFixture()) {
        val first = render()
        live = view(revision = 2)
        val second = render(first.key)
        assertFalse(port.readRow(first.key, 2, task, exports::add))
        assertFalse(port.readRow(second.key.copy(display = UUID.randomUUID()), 2, task, exports::add))
        assertFalse(port.readRow(second.key, 2, task.copy(route = UUID.randomUUID()), exports::add))
        assertFalse(port.readRow(second.key, 0, task, exports::add))
        assertTrue(port.readRow(second.key, 2, task, exports::add))
        assertEquals("2\t1\tBUTTON\tSHOWN\tNext", exports.last().text)
        assertEquals(3, exports.size)
    }

    @Test fun wrongOrMissingBaseGetsAtMostOneFreshFullPerSelection() = with(GuestFixture()) {
        val first = render()
        val wrong = first.key.copy(display = UUID.randomUUID())
        assertEquals(first.text, render(wrong).text)
        assertFalse(port.read(task, wrong) { fail("unbounded refresh") })
        assertFalse(port.read(task, null) { fail("missing base") })
        assertEquals("delta 1 1", render(first.key).text)
    }

    @Test fun conflictingContentAtSameRevisionInvalidatesOldRows() = with(GuestFixture()) {
        val first = render()
        assertNull(port.received(read(first.key), live!!, arrayOf(rows[1])))
        assertFalse(port.readRow(first.key, 1, task, exports::add))
        assertEquals(1, exports.size)
    }

    @Test fun aForgedFieldOrDuplicateInvalidatesTheWholeObservation() {
        for (case in 1..4) with(GuestFixture()) {
            val other = when (case) {
                1 -> VisibleField(GuestField(Role.BUTTON, "Next"), State.SHOWN)
                2 -> VisibleField(GuestField(Role.TEXT, "synthetic://private"), State.SHOWN)
                3 -> VisibleField(caption, State.DISABLED)
                else -> rows[0]
            }
            assertNull(port.received(read(), live!!, arrayOf(rows[0], other)))
            assertTrue(exports.isEmpty())
            assertFalse(port.read(task, null) { fail("invalid surface") })
        }
    }

    @Test fun labelLimitsCountUtf8BytesAndRejectRowInjection() {
        fun label(s: String) = GuestCatalog.review(listOf(GuestField(Role.TEXT, s)))
        assertNotNull(label("🟦".repeat(24)))
        for (invalid in listOf("🟦".repeat(25), "\uD800", "A\nB", "A\tB", "X\u2029Y", "", "   ")) {
            assertNull(label(invalid))
        }
    }

    @Test fun reviewedCapacityIsBoundedWithoutTruncatingRows() {
        val fields = MutableList(24) { GuestField(Role.BUTTON, "🟦".repeat(24)) }
        val catalog = GuestCatalog.review(fields)!!
        val observations = fields.map { VisibleField(it, State.DISABLED) }.toTypedArray()
        assertNull(GuestCatalog.review(fields + GuestField(Role.TEXT, "extra")))
        assertNull(GuestCatalog.review(listOf(fields[0], fields[0])))
        fields.clear()
        val key = ViewKey(UUID.randomUUID(), Long.MAX_VALUE)
        val result = catalog.snapshot(key, observations)!!.encode(null)
        assertEquals(25, result.text.lines().size)
        assertTrue(result.text.toByteArray().size < 3072)
        assertNull(catalog.snapshot(key, observations + observations[0]))
    }
}
