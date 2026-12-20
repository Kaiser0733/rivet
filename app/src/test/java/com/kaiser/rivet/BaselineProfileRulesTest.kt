package com.kaiser.rivet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineProfileRulesTest {
    private val profile: String by lazy {
        listOf(File("src/main/baseline-prof.txt"), File("app/src/main/baseline-prof.txt"))
            .first { it.isFile }.readText()
    }

    @Test fun startupAndChatClassesExistInTheProfile() {
        val classes = profile.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                line.removePrefix("HSPL").removePrefix("L")
                    .substringBefore(";").substringBefore("->").replace('/', '.')
            }
        assertTrue("profile is empty", classes.isNotEmpty())
        val loader = BaselineProfileRulesTest::class.java.classLoader!!
        for (name in classes) {
            Class.forName(name, false, loader)
        }
        for (required in listOf(
            "com.kaiser.rivet.RivetApplication",
            "com.kaiser.rivet.MainActivity",
            "com.kaiser.rivet.chat.ChatViewModel",
            "com.kaiser.rivet.ui.chat.ChatScreenKt",
        )) {
            assertTrue("profile must cover $required", required in classes)
        }
    }
}
