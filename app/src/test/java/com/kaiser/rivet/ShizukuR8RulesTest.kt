package com.kaiser.rivet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuR8RulesTest {
    private val rules: String by lazy {
        listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro"))
            .first { it.isFile }.readText()
    }

    @Test
    fun shizukuUserServiceAndAidlStubsStayNamed() {
        val aidl = listOf(
            File("app/src/main/aidl/com/kaiser/rivet/shizuku"),
            File("../app/src/main/aidl/com/kaiser/rivet/shizuku"),
            File("src/main/aidl/com/kaiser/rivet/shizuku"),
        ).first { it.isDirectory }
        val interfaces = aidl.listFiles { file -> file.extension == "aidl" }!!
            .mapNotNull { file ->
                Regex("""\binterface\s+(\w+)""").find(file.readText())?.groupValues?.get(1)
            }
        assertTrue(interfaces.isNotEmpty())
        for (name in interfaces) {
            val type = "com.kaiser.rivet.shizuku.$name"
            assertTrue("missing keep rule for $type", rules.contains("-keep interface $type { *; }"))
            assertTrue("missing keep rule for $type\$Stub", rules.contains("-keep class $type\$Stub { *; }"))
            assertTrue("missing keep rule for $type\$Stub\$Proxy", rules.contains("-keep class $type\$Stub\$Proxy { *; }"))
        }
        assertTrue(rules.contains("-keep class com.kaiser.rivet.shizuku.ShizukuShellService { *; }"))
        assertTrue(rules.contains("-keep class com.kaiser.rivet.shizuku.ShizukuShellResult { *; }"))
    }
}
