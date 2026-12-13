package com.kaiser.rivet.browser.companion.engine

import java.util.UUID

internal class BrowserTabs(
    private val port: ManualBrowserPort,
    restored: BrowserProfileStore.Layout? = null
) {
    enum class Result { CHANGED, SAME, FULL, HELD }
    private class Slot(val id: UUID = UUID.randomUUID(), var unavailable: Boolean = false) {
        var visited = false
        var home: String? = null
    }

    private val slots = MutableList(restored?.count ?: 1) { Slot(unavailable = restored != null) }
    var selected = restored?.selected ?: 0
        private set
    var live: TabVisit? = null
        private set

    val current get() = slots[selected].id
    val count get() = slots.size
    val unavailable get() = slots[selected].unavailable

    val home get() = slots[selected].home.takeIf { unavailable }

    fun rememberHome(visit: TabVisit, origin: String?) {
        if (visit === live) slots[selected].home = origin
    }

    fun layout() = BrowserProfileStore.Layout(count, selected)

    fun activate(): TabVisit? {
        live?.let { return it }
        if (!port.available) return null
        val visit = TabVisit(current)
        if (!port.openBlank(visit)) return null
        live = visit
        return visit
    }

    fun release(): Boolean {
        val current = live ?: return true
        if (!port.release(current)) return false
        live = null
        slots[selected].unavailable = slots[selected].visited || slots[selected].unavailable
        return true
    }

    fun add(): Result {
        if (count == 2) return Result.FULL
        if (!release()) return Result.HELD
        slots.add(Slot())
        selected = slots.lastIndex
        return Result.CHANGED
    }

    fun select(index: Int): Result {
        if (index !in slots.indices || selected == index) return Result.SAME
        if (!release()) return Result.HELD
        selected = index
        return Result.CHANGED
    }

    fun close(): Result {
        if (!release()) return Result.HELD
        slots.removeAt(selected)
        if (slots.isEmpty()) slots.add(Slot())
        selected = selected.coerceAtMost(slots.lastIndex)
        return Result.CHANGED
    }

    fun begin(load: Load, command: Navigation): Boolean {
        if (load.visit !== live || !port.navigate(load, command)) return false
        slots[selected].visited = true
        slots[selected].unavailable = false
        return true
    }
}
