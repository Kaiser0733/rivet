package com.kaiser.rivet.browser.companion.engine

import android.util.AtomicFile
import java.io.File

// Only the slot layout is restorable. Never deserialize an engine session or navigation here.
internal class BrowserProfileStore(noBackupDir: File) {
    class Layout(val count: Int, val selected: Int) {
        init { require(count in 1..2 && selected in 0 until count) }
    }

    private val storage = AtomicFile(File(noBackupDir, "manual-tabs.v1"))

    fun read(): Layout? = runCatching {
        storage.openRead().use {
            if (it.read() != 1) return null
            val count = it.read()
            val selected = it.read()
            if (it.read() != (1 xor count xor selected) || it.read() != -1) return null
            Layout(count, selected)
        }
    }.getOrNull()

    fun save(layout: Layout): Boolean {
        val stream = runCatching { storage.startWrite() }.getOrNull() ?: return false
        return try {
            val check = 1 xor layout.count xor layout.selected
            stream.write(byteArrayOf(1, layout.count.toByte(), layout.selected.toByte(), check.toByte()))
            storage.finishWrite(stream)
            true
        } catch (_: Exception) {
            storage.failWrite(stream)
            false
        }
    }
}
