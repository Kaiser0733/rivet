package com.kaiser.rivet.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class TerminalHandleModelTest {
    @Test fun selectionModelExposesHandleAnchorsAndDraggingBothEnds() {
        val handleClass = runCatching {
            Class.forName("com.kaiser.rivet.ui.terminal.TerminalSelectionHandle")
        }.getOrNull()
        assertNotNull("TerminalSelectionHandle model is missing", handleClass)
        val handles = handleClass!!.enumConstants.orEmpty()
        val start = handles.firstOrNull { it.toString() == "Start" }
        val end = handles.firstOrNull { it.toString() == "End" }
        assertNotNull("Start handle is missing: ${handles.toList()}", start)
        assertNotNull("End handle is missing: ${handles.toList()}", end)

        val api = runCatching {
            Class.forName("com.kaiser.rivet.ui.terminal.TerminalSelectionKt")
        }.getOrNull()
        assertNotNull("TerminalSelection API class is missing", api)
        val drag = api!!.methods.firstOrNull { it.name == "dragHandle" && it.parameterCount == 3 }
        assertNotNull("dragHandle model function is missing", drag)

        val selection = TerminalTextSelection(TerminalTextPosition(2, 3), TerminalTextPosition(4, 7))
        val movedEnd = drag!!.invoke(null, selection, end, TerminalTextPosition(6, 1)) as TerminalTextSelection
        assertEquals(TerminalTextSelection(TerminalTextPosition(2, 3), TerminalTextPosition(6, 1)), movedEnd)
        val movedStart = drag.invoke(null, selection, start, TerminalTextPosition(1, 2)) as TerminalTextSelection
        assertEquals(TerminalTextSelection(TerminalTextPosition(1, 2), TerminalTextPosition(4, 7)), movedStart)
        val crossedStart = drag.invoke(null, selection, start, TerminalTextPosition(8, 0)) as TerminalTextSelection
        assertEquals(TerminalTextSelection(TerminalTextPosition(4, 7), TerminalTextPosition(4, 7)), crossedStart)
        val crossedEnd = drag.invoke(null, selection, end, TerminalTextPosition(0, 0)) as TerminalTextSelection
        assertEquals(TerminalTextSelection(TerminalTextPosition(2, 3), TerminalTextPosition(2, 3)), crossedEnd)

        val spanClass = runCatching {
            Class.forName("com.kaiser.rivet.ui.terminal.TerminalRowSpan")
        }.getOrNull()
        assertNotNull("TerminalRowSpan geometry model is missing", spanClass)
        val spanCtor = spanClass!!.getConstructor(
            Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
        )
        val anchorsMethod = api.methods.firstOrNull { it.name == "handleAnchors" && it.parameterCount == 4 }
        assertNotNull("handleAnchors geometry function is missing", anchorsMethod)
        val anchors = anchorsMethod!!.invoke(
            null, selection, 10f, 8f,
            mapOf(2 to spanCtor.newInstance(100f, 17f), 4 to spanCtor.newInstance(150f, 17f)),
        ) as List<*>
        assertEquals(2, anchors.size)
        fun read(anchor: Any?, getter: String): Any? =
            anchor!!.javaClass.methods.first { it.name == getter && it.parameterCount == 0 }.invoke(anchor)
        val anchorsByHandle = anchors.associateBy { read(it, "getHandle")?.toString() }
        val startAnchor = anchorsByHandle.getValue("Start")
        assertEquals(selection.start, read(startAnchor, "getPosition"))
        assertEquals(38f, read(startAnchor, "getX"))
        assertEquals(117f, read(startAnchor, "getY"))
        val endAnchor = anchorsByHandle.getValue("End")
        assertEquals(selection.end, read(endAnchor, "getPosition"))
        assertEquals(88f, read(endAnchor, "getX"))
        assertEquals(167f, read(endAnchor, "getY"))
        val missingRow = anchorsMethod.invoke(null, selection, 10f, 8f, mapOf(2 to spanCtor.newInstance(100f, 17f))) as List<*>
        assertEquals(1, missingRow.size)
    }
}
