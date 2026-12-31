import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.Sync

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val packagedNotices by tasks.registering(Sync::class) {
    from(rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.md"))
    into(layout.buildDirectory.dir("generated/rivet-notices"))
}

android {
    // Local inference is pinned to llama.cpp v0.9.0
    // (cd959bae99ff4bed22bef2604f45241c09bbb8c8). CI clones that tag, builds
    // app/src/main/cpp for arm64-v8a only (CPU; no Vulkan/OpenCL), and packages
    // the resulting librivet_llama.so from app/src/main/jniLibs.
    namespace = "com.kaiser.rivet"
    compileSdk = 35

    // Use a narrow generated asset directory; using the project root here
    // overlaps Gradle lint outputs and breaks task dependency validation.
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/rivet-notices"))

    defaultConfig {
        applicationId = "com.kaiser.rivet"
        manifestPlaceholders["rivetAlarmTrial"] = providers.gradleProperty("rivetAlarmTrial").orNull == "true"
        minSdk = 26
        targetSdk = 35
        versionCode = 44
        versionName = "2.2.0"
    }

    sourceSets.getByName("main") {
        aidl.srcDir(rootProject.file("browser-ipc/src/main/aidl"))
        java.srcDir(rootProject.file("browser-ipc/src/main/java"))
    }

    buildFeatures {
        aidl = true
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    signingConfigs {
        // Public android/android debug credentials. Committing this key lets
        // consecutive CI debug APKs install over each other without forcing an
        // uninstall; the release certificate is a different key that never
        // enters the repository.
        create("pinnedDebug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("pinnedDebug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // CI supplies release signing through these env vars (decoded
            // from GitHub Secrets). With any of them unset the release
            // stays unsigned — never a silent fallback to the debug key.
            // See RELEASE_PROCESS.md.
            val ksFile = System.getenv("RIVET_KEYSTORE_FILE")
            val ksPassword = System.getenv("RIVET_KEYSTORE_PASSWORD")
            val ksAlias = System.getenv("RIVET_KEY_ALIAS")
            val ksKeyPassword = System.getenv("RIVET_KEY_PASSWORD")
            if (ksFile != null && ksPassword != null && ksAlias != null &&
                ksKeyPassword != null && rootProject.file(ksFile).exists()
            ) {
                signingConfig = signingConfigs.create("production") {
                    storeFile = rootProject.file(ksFile)
                    storePassword = ksPassword
                    keyAlias = ksAlias
                    keyPassword = ksKeyPassword
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Recycle Robolectric sandboxes before the 16 MiB workspace boundary fixtures.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "1400m"
    forkEvery = 80
    // CI may cache compilation, but every test must execute on every run.
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}

tasks.named("preBuild").configure {
    dependsOn(packagedNotices)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":terminal-emulator"))
    implementation(project(":toolchain"))
    val composeBom = platform("androidx.compose:compose-bom:2025.03.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.runtime:runtime-saveable")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // DnsOverHttps for the update client's secure-DNS fallback; the core artifact does not carry it.
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("com.android.tools.build:apksig:8.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.eclipse.jgit:org.eclipse.jgit:6.10.1.202505221210-r")
    // Reader-mode HTML extraction. Jsoup is small, maintained, and Android-safe.
    implementation("org.jsoup:jsoup:1.18.3")
    // Optional shell-user commands through a Shizuku UserService. The API/provider
    // versions are the latest on Maven Central and follow RikkaApps/Shizuku-API.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
