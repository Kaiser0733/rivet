package com.kaiser.rivet.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPagingModelTest {
    private fun api(): Class<*>? = runCatching {
        Class.forName("com.kaiser.rivet.ui.chat.ChatPagingKt")
    }.getOrNull()

    private fun keyClass(): Class<*>? = runCatching {
        Class.forName("com.kaiser.rivet.ui.chat.ChatPagingKey")
    }.getOrNull()

    private fun windowClass(): Class<*>? = runCatching {
        Class.forName("com.kaiser.rivet.ui.chat.ChatPagingWindow")
    }.getOrNull()

    private fun newKey(cls: Class<*>, id: Long, activity: Boolean = false): Any =
        cls.getConstructor(Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .newInstance(id, activity)

    private fun newWindow(cls: Class<*>, size: Int = 8, pinned: Any? = null): Any =
        cls.getConstructor(Int::class.javaPrimitiveType, keyClass()!!).newInstance(size, pinned)

    private fun get(obj: Any, name: String): Any? =
        obj.javaClass.methods.first { it.name == name && it.parameterCount == 0 }.invoke(obj)

    private fun plan(
        api: Class<*>, entries: List<Int>, window: Any, hasOlder: Boolean = false,
        alwaysVisible: Set<Int> = emptySet(),
    ): Any {
        val keyClass = keyClass()!!
        val method = api.methods.first { it.name == "chatPagingPlan" && it.parameterCount == 4 }
        val key: (Int) -> Any? = { value ->
            if (value in alwaysVisible) null else newKey(keyClass, value.toLong())
        }
        return method.invoke(null, entries, key, window, hasOlder)!!
    }

    @Test fun pagingWindowReveals8Then16ThenAll() {
        val api = api()
        assertNotNull("ChatPaging API class is missing", api)
        val windowClass = windowClass()
        assertNotNull("ChatPagingWindow model is missing", windowClass)
        val entries = (1..20).toList()
        val initialWindow = newWindow(windowClass!!)
        val first = plan(api!!, entries, initialWindow)
        assertEquals((13..20).toList(), get(first, "getVisible"))
        assertEquals(12, get(first, "getHiddenOlder"))
        assertEquals(true, get(first, "getCanLoadOlder"))

        val secondWindow = get(first, "getWindowAfterLoadEarlier")!!
        val second = plan(api, entries, secondWindow)
        assertEquals((5..20).toList(), get(second, "getVisible"))
        assertEquals(4, get(second, "getHiddenOlder"))

        val thirdWindow = get(second, "getWindowAfterLoadEarlier")!!
        val third = plan(api, entries, thirdWindow, hasOlder = false)
        assertEquals(entries, get(third, "getVisible"))
        assertEquals(0, get(third, "getHiddenOlder"))
        assertEquals(false, get(third, "getCanLoadOlder"))
        val withDbOlder = plan(api, entries, thirdWindow, hasOlder = true)
        assertEquals(true, get(withDbOlder, "getCanLoadOlder"))
    }

    @Test fun eightMessagesNeedNoChunkAndAlwaysVisibleRowsNeverPageOut() {
        val api = api()
        assertNotNull("ChatPaging API class is missing", api)
        val windowClass = assertNotNull("ChatPagingWindow model is missing", windowClass()).let { windowClass()!! }
        val eight = plan(api!!, (1..8).toList(), newWindow(windowClass))
        assertEquals((1..8).toList(), get(eight, "getVisible"))
        assertEquals(0, get(eight, "getHiddenOlder"))
        assertEquals(false, get(eight, "getCanLoadOlder"))

        val entries = listOf(-1, -2) + (1..10).toList() + listOf(-3)
        val mixed = plan(api, entries, newWindow(windowClass), alwaysVisible = setOf(-1, -2, -3))
        val visible = get(mixed, "getVisible") as List<*>
        assertTrue("tool/alarm/notice rows must stay rendered: $visible",
            listOf(-1, -2, -3).all { it in visible })
        assertEquals((3..10).toList(), visible.filter { it is Int && it > 0 })
        assertEquals(2, get(mixed, "getHiddenOlder"))
        assertEquals(true, get(mixed, "getCanLoadOlder"))
    }

    @Test fun pinnedWindowStaysOnTheOldestVisibleMessageWhenMessagesAppendOrPrepend() {
        val api = api()
        assertNotNull("ChatPaging API class is missing", api)
        val keyClass = keyClass()
        assertNotNull("ChatPagingKey model is missing", keyClass)
        val windowClass = windowClass()
        assertNotNull("ChatPagingWindow model is missing", windowClass)
        val pinned = newKey(keyClass!!, 3)
        val window = newWindow(windowClass!!, 8, pinned)
        val base = plan(api!!, (1..10).toList(), window)
        assertEquals((3..10).toList(), get(base, "getVisible"))

        val appended = plan(api, (1..11).toList(), window)
        assertEquals((3..11).toList(), get(appended, "getVisible"))
        assertEquals(2, get(appended, "getHiddenOlder"))

        val prepended = plan(api, listOf(101, 102) + (1..11).toList(), window)
        assertEquals((3..11).toList(), get(prepended, "getVisible"))
        assertEquals(4, get(prepended, "getHiddenOlder"))

        val anchorApi = api.methods.firstOrNull { it.name == "chatPagingAnchorIndex" && it.parameterCount == 2 }
        assertNotNull("chatPagingAnchorIndex model is missing", anchorApi)
        val before = listOf("header/2", "answer/2", "header/3", "answer/3")
        val after = listOf("header/1", "answer/1") + before
        assertEquals(2, anchorApi!!.invoke(null, listOf("header/2", "answer/2"), after))
        assertEquals("header/2", after[2])
        assertEquals(1, anchorApi.invoke(null, listOf("header/replaced", "answer/2"), before))
    }

    @Test fun thinkToolRowsRideWithOwnerAndNeverTakePageSlots() {
        val api = api()
        assertNotNull("ChatPaging API class is missing", api)
        val keyClass = keyClass()
        assertNotNull("ChatPagingKey model is missing", keyClass)
        val windowClass = windowClass()
        assertNotNull("ChatPagingWindow model is missing", windowClass)
        val keyClassRef = keyClass!!
        // Encoded entries: n000 is a real message (eventId n), n001/n002 are its think/tool rows.
        val entries = listOf(1000, 1001, 1002, 2000, 2001, 3000, 3001, 4000, 4001, -7)
        val method = api!!.methods.first { it.name == "chatPagingPlan" && it.parameterCount == 4 }
        val key: (Int) -> Any? = { value ->
            when {
                value < 0 -> null
                value % 1000 == 0 -> newKey(keyClassRef, (value / 1000).toLong(), activity = false)
                else -> newKey(keyClassRef, (value / 1000).toLong(), activity = true)
            }
        }
        val plan = method.invoke(null, entries, key, newWindow(windowClass!!, size = 2), false)!!
        val visible = get(plan, "getVisible") as List<*>
        assertEquals("only the latest two turns and their process rows plus always-visible notice",
            listOf(3000, 3001, 4000, 4001, -7), visible)
        assertEquals(2, get(plan, "getHiddenOlder"))
        assertEquals(true, get(plan, "getCanLoadOlder"))
        val appended = method.invoke(null, entries + listOf(5000, 5001), key, newWindow(windowClass, size = 2), false)!!
        assertTrue("new real turn and its process rows show",
            listOf(4000, 4001, 5000, 5001).all { it in (get(appended, "getVisible") as List<*>) })
        assertFalse("older hidden process rows stay hidden", 3001 in (get(appended, "getVisible") as List<*>))
    }
}
