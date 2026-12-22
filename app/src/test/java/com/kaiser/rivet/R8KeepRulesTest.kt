package com.kaiser.rivet

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.GoalPause
import java.io.File
import java.lang.reflect.Modifier
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class R8KeepRulesTest {
    private val rules: String by lazy {
        listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro"))
            .first { it.isFile }.readText()
    }

    @Test fun jniBridgeSymbolsAndCallbackStayNamed() {
        assertTrue(rules.contains("-keepclasseswithmembernames,includedescriptorclasses class com.kaiser.rivet.local.LlamaBridge"))
        assertTrue(rules.contains("-keepclasseswithmembernames,includedescriptorclasses class com.kaiser.rivet.runtime.CommandNative"))
        assertTrue(rules.contains("-keepclasseswithmembernames,includedescriptorclasses class com.termux.terminal.JNI"))
        assertTrue(rules.contains("-keepclassmembers class com.kaiser.rivet.local.LlamaBridge\$generate\$callback\$1"))
        assertTrue(rules.contains("public void onToken(java.lang.String);"))

        val callback = Class.forName("com.kaiser.rivet.local.LlamaBridge\$generate\$callback\$1",
            false, AgentMessage::class.java.classLoader)
        val method = callback.getDeclaredMethod("onToken", String::class.java)
        assertTrue(Modifier.isPublic(method.modifiers))
    }

    @Test fun browserIpcAidlInterfacesAndStubsStayNamed() {
        val aidl = listOf(
            File("browser-ipc/src/main/aidl/com/kaiser/rivet/browser/ipc"),
            File("../browser-ipc/src/main/aidl/com/kaiser/rivet/browser/ipc"),
        ).first { it.isDirectory }
        val interfaces = aidl.listFiles { file -> file.extension == "aidl" }!!
            .map { file ->
                Regex("""\binterface\s+(\w+)""").find(file.readText())!!.groupValues[1]
            }
        assertTrue(interfaces.isNotEmpty())
        for (name in interfaces) {
            val type = "com.kaiser.rivet.browser.ipc.$name"
            assertTrue("missing keep rule for $type", rules.contains("-keep interface $type { *; }"))
            assertTrue("missing keep rule for $type\$Stub", rules.contains("-keep class $type\$Stub { *; }"))
            assertTrue("missing keep rule for $type\$Stub\$Proxy", rules.contains("-keep class $type\$Stub\$Proxy { *; }"))
        }
    }

    @Test fun optionalDesktopReferencesAreDontWarned() {
        assertTrue(rules.contains("-dontwarn java.lang.management.**"))
        assertTrue(rules.contains("-dontwarn javax.management.**"))
        assertTrue(rules.contains("-dontwarn org.slf4j.impl.StaticLoggerBinder"))
    }

    @Test fun serializationLookupMembersStayForAppModels() {
        assertTrue(rules.contains("@kotlinx.serialization.Serializable class com.kaiser.rivet.**"))
        assertTrue(rules.contains("kotlinx.serialization.KSerializer serializer(...);"))
    }

    @Test fun everySerializableModelHasACompiledSerializerAndRepresentativeRoundTrips() {
        val roots = listOf(File("build/tmp/kotlin-classes/debug"),
            File("app/build/tmp/kotlin-classes/debug")).filter { it.isDirectory }
        assertTrue("compiled debug classes not found", roots.isNotEmpty())
        val loader = AgentMessage::class.java.classLoader!!
        val models = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "class" }.mapNotNull { file ->
                val text = String(file.readBytes(), Charsets.ISO_8859_1)
                if (!text.contains("Lkotlinx/serialization/Serializable;")) return@mapNotNull null
                val name = file.relativeTo(root).path
                    .removeSuffix(".class").replace(File.separatorChar, '.')
                Class.forName(name, false, loader)
            }
        }.filter { it.isAnnotationPresent(Serializable::class.java) }
            .distinctBy { it.name }

        assertTrue("expected serializable models, found ${models.size}", models.size >= 30)
        for (model in models) {
            val serializer = compiledSerializer(model)
            assertTrue(model.name, serializer.descriptor.serialName.isNotBlank())
        }

        val message = AgentMessage.user("probe")
        assertEquals(message, Json.decodeFromString(AgentMessage.serializer(),
            Json.encodeToString(AgentMessage.serializer(), message)))
        assertEquals(GoalPause.User, Json.decodeFromString(GoalPause.serializer(),
            Json.encodeToString(GoalPause.serializer(), GoalPause.User)))
    }

    private fun compiledSerializer(type: Class<*>): KSerializer<*> {
        val companion = type.declaredFields.firstOrNull { it.name == "Companion" }?.let { field ->
            field.isAccessible = true
            field.get(null)
        }
        companion?.let { target ->
            serializerMethod(target.javaClass, target)?.let { return it }
        }
        val instanceField = type.declaredFields.firstOrNull {
            it.name == "INSTANCE" && Modifier.isStatic(it.modifiers)
        }
        val instance = instanceField?.let { field ->
            field.isAccessible = true
            field.get(null)
        }
        serializerMethod(type, instance)?.let { return it }
        throw AssertionError("no compiled serializer on ${type.name}")
    }

    private fun serializerMethod(owner: Class<*>, target: Any?): KSerializer<*>? {
        val method = owner.methods.firstOrNull { it.name == "serializer" && it.parameterCount == 0 }
            ?: return null
        method.isAccessible = true
        val receiver = if (Modifier.isStatic(method.modifiers)) null else target
        return method.invoke(receiver) as? KSerializer<*>
    }
}
