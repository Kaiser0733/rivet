package com.kaiser.rivet.browser.companion.control

import android.content.Context
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.*
import java.util.UUID
import java.util.zip.CRC32

internal enum class Disposition(val code: Int) {
    PREPARED(1), CANCELLED(2), MAY_HAVE_SENT(3), VERIFIED(4)
}

// Single writer. An invalid or full ledger closes admission; never recreate or evict on error.
internal class BrowserDispatchJournal(directory: File) : Closeable {
    constructor(context: Context) : this(context.noBackupFilesDir)

    private val rows = mutableMapOf<UUID, Disposition>()
    private val file = FileChannel.open(File(directory, "browser-receipts.v1").toPath(), CREATE, READ, WRITE)
    private var healthy = false
    private var live: UUID? = null

    init {
        try {
            checkNotNull(file.tryLock())
            FileChannel.open(directory.toPath(), READ).use { it.force(true) }
            check(file.size() <= MAX_ROWS * ROW_SIZE && file.size() % ROW_SIZE == 0L)
            while (file.position() < file.size()) readRow()
            healthy = true
            // No handoff can precede a durable MAY_HAVE_SENT.
            rows.filterValues { it == Disposition.PREPARED }.keys.forEach { append(it, Disposition.CANCELLED) }
        } catch (e: Exception) {
            file.close()
            throw e
        }
    }

    fun unresolved() = !healthy || Disposition.MAY_HAVE_SENT in rows.values ||
        Disposition.PREPARED in rows.values

    fun receipt(id: UUID): Disposition? = rows[id]

    fun prepare(id: UUID): Boolean {
        if (unresolved() || id in rows) return false
        check(file.size() <= (MAX_ROWS - 3) * ROW_SIZE)
        append(id, Disposition.PREPARED)
        live = id
        return true
    }

    fun mark(id: UUID) {
        check(live == id)
        append(id, Disposition.MAY_HAVE_SENT)
    }

    fun abort(id: UUID) {
        check(live == id)
        live = null
        append(id, Disposition.CANCELLED)
    }

    fun cross(id: UUID, handoff: () -> Boolean): Disposition {
        check(healthy && live == id && rows[id] == Disposition.MAY_HAVE_SENT)
        // Drop the only cancellation right before entering code that can throw after sending.
        live = null
        if (handoff()) return Disposition.MAY_HAVE_SENT
        append(id, Disposition.CANCELLED)
        return Disposition.CANCELLED
    }

    fun verify(id: UUID) {
        check(live == null)
        append(id, Disposition.VERIFIED)
    }

    private fun append(id: UUID, next: Disposition) {
        check(healthy && permits(rows[id], next))
        healthy = false
        val row = ByteBuffer.allocate(ROW_SIZE)
        row.putInt(MAGIC).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
        row.putInt(next.code).putInt(checksum(row))
        row.flip()
        while (row.hasRemaining()) check(file.write(row) > 0)
        file.force(true)
        rows[id] = next
        healthy = true
    }

    private fun readRow() {
        val row = ByteBuffer.allocate(ROW_SIZE)
        while (row.hasRemaining()) check(file.read(row) > 0)
        row.flip()
        check(row.int == MAGIC)
        val id = UUID(row.long, row.long)
        val code = row.int
        check(row.int == checksum(row))
        val next = Disposition.entries.single { it.code == code }
        check(permits(rows[id], next))
        rows[id] = next
    }

    private fun permits(previous: Disposition?, next: Disposition): Boolean = when (previous) {
        null -> next == Disposition.PREPARED
        Disposition.PREPARED -> next == Disposition.CANCELLED || next == Disposition.MAY_HAVE_SENT
        Disposition.MAY_HAVE_SENT -> next == Disposition.CANCELLED || next == Disposition.VERIFIED
        else -> false
    }

    private fun checksum(row: ByteBuffer) = CRC32().apply {
        update(row.array(), 0, ROW_SIZE - Int.SIZE_BYTES)
    }.value.toInt()

    override fun close() {
        healthy = false
        file.close()
    }

    private companion object {
        const val MAGIC = 0x52425631
        const val ROW_SIZE = 28
        const val MAX_ROWS = 12_288L
    }
}
