package com.kaiser.rivet.runtime

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Android 11+ hides installed packages unless <queries> declares them, so
 * TermuxBridge.installed() would report "Not installed" on a phone that has Termux.
 */
class TermuxVisibilityTest {
    private val main = listOf(File("src/main"), File("app/src/main"))
        .first { it.isDirectory }
    private val manifest = File(main, "AndroidManifest.xml")

    @Test fun queriesDeclareTheTermuxPackageForVisibility() {
        assertTrue(manifest.isFile)
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(manifest).documentElement
        val queries = root.getElementsByTagName("queries")
        assertEquals(1, queries.length)
        val packages = (queries.item(0) as Element).getElementsByTagName("package")
        val names = (0 until packages.length)
            .map { (packages.item(it) as Element).getAttribute("android:name") }
        assertEquals(listOf("com.kaiser.rivet.browser", "com.termux", "moe.shizuku.privileged.api"), names)
    }

    @Test fun theTermuxResultReceiptHasNoPublicAndroidEntryPoint() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(manifest).documentElement
        val receivers = root.getElementsByTagName("receiver")
        val entries = (0 until receivers.length).map { receivers.item(it) as Element }
        assertEquals(2, entries.size)
        val byName = entries.associateBy { it.getAttribute("android:name") }
        assertEquals(setOf(".runtime.TermuxResultReceiver", ".alarm.ModelAlarmReceiver"), byName.keys)
        for (entry in entries) assertEquals("false", entry.getAttribute("android:exported"))
        val receiver = byName.getValue(".runtime.TermuxResultReceiver")
        assertEquals(0, receiver.getElementsByTagName("intent-filter").length)
        val alarm = byName.getValue(".alarm.ModelAlarmReceiver")
        assertEquals(1, alarm.getElementsByTagName("intent-filter").length)
        val actions = alarm.getElementsByTagName("action")
        val names = (0 until actions.length).map { (actions.item(it) as Element).getAttribute("android:name") }
        val expected = listOf(
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.MY_PACKAGE_REPLACED",
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
        )
        assertEquals(expected.sorted(), names.sorted())
    }
}
