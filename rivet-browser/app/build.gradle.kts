import java.security.MessageDigest
import java.util.HexFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The old, rejected frontend is useful only for compile-time API compatibility.
// Keep all outputs and source sets separate. Never package a stock engine.
val apiCheck = providers.gradleProperty("rivet.gve.checkOnly").orNull?.toBooleanStrict() ?: false
val apiPath = providers.gradleProperty("rivet.gve.api").orNull
check(apiCheck == (apiPath != null)) { "API checks need both checkOnly=true and a pinned API JAR." }
check(!providers.gradleProperty("rivet.gve.aar").isPresent &&
    !providers.gradleProperty("rivet.gve.sha256").isPresent) {
    "Engine inputs only belong to the separate SDK 37.2 build."
}
if (apiCheck) {
    val allowed = setOf(":app:compileDebugKotlin", ":app:compileReleaseKotlin")
    val requested = gradle.startParameter.taskNames
    check(requested.isNotEmpty() && requested.all { it in allowed }) {
        "API-only mode cannot assemble, install, run or package an application."
    }
    val jar = file(checkNotNull(apiPath))
    check(jar.isFile && jar.length() == 1665712L &&
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar.readBytes())) ==
        "736c6044f2bd19b829f5938274bcf6be573ddcaa3bd8701088cab09b3464052f") {
        "Wrong API JAR; only the reviewed 162.0.20261204170453 declarations are accepted."
    }
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("api-check-only"))
    dependencies.add("compileOnly", files(jar))
}

android {
    namespace = "com.kaiser.rivet.browser.companion"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kaiser.rivet.browser"
        minSdk = 28
        targetSdk = 35
    }

    buildFeatures.aidl = true
    sourceSets.getByName("main") {
        aidl.srcDir(rootProject.file("../browser-ipc/src/main/aidl"))
        java.srcDir(rootProject.file("../browser-ipc/src/main/java"))
        java.srcDir(if (apiCheck) "src/qualified/java" else "src/inert/java")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

val verifyInertRuntime by tasks.registering {
    val runtimes = listOf("debug", "release").map { files(configurations.named("${it}RuntimeClasspath")) }
    inputs.files(runtimes)
    doLast {
        // E0 has no approved renderer. A new dependency requires a new review.
        val pinned = mapOf(
            "kotlin-stdlib-2.1.10.jar" to "5f2ac1ca8dc8b37a3f4314e716d36969ebf0227a75181d32699d0a8f645b1c21",
            "annotations-13.0.jar" to "ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478",
        )
        for (runtime in runtimes) {
            val jars = runtime.files
            val matches = jars.map { it.name }.sorted() == pinned.keys.sorted() && jars.all { file ->
                val expected = pinned[file.name] ?: return@all false
                val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                HexFormat.of().formatHex(digest) == expected
            }
            check(matches) { "Unreviewed companion runtime. E0 permits only the inert build." }
        }
    }
}

tasks.named("preBuild") {
    dependsOn(verifyInertRuntime)
}
