plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// vYEAR.MONTH.PATCH, the scheme SAND Harbor's apps use, worked out by
// scripts/version.sh on every build: the commit's month, and the commit count,
// which is also the versionCode, so each build installs over the last.
// -PcobaltVersionName / -PcobaltVersionCode win, for a release to stamp. With
// no sh or git (an IDE without them on its PATH) the build still works, as
// "dev"; a shallow clone answers patch 0, and versionCode, which Android needs
// to be at least 1, is then 1.
fun stamped(name: String): String? = (findProperty(name) as String?)?.trim()?.takeIf { it.isNotEmpty() }

val asked: List<String>? by lazy {
    runCatching {
        val out = providers.exec {
            workingDir = rootDir
            commandLine("sh", "scripts/version.sh", "--all")
            isIgnoreExitValue = true
        }
        if (out.result.get().exitValue != 0) null
        else out.standardOutput.asText.get().lines().map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.size == 3 }
    }.getOrNull()
}

val cobaltVersionName: String = stamped("cobaltVersionName") ?: asked?.get(0) ?: "dev"
val cobaltVersionCode: Int = ((stamped("cobaltVersionCode") ?: asked?.get(1))?.toIntOrNull() ?: 0).coerceAtLeast(1)

android {
    namespace = "io.cobalt.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.cobalt.tv"
        // Fire OS 6: the 2nd-gen Fire TV Stick 4K / 4K Max and later.
        minSdk = 25
        targetSdk = 34
        versionCode = cobaltVersionCode
        versionName = cobaltVersionName

        // Fire TVs are ARM: 32-bit userspace on most sticks, 64-bit on the newest.
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the release key when the build is handed one
            // (ANDROID_KEYSTORE*), so each release installs over the last;
            // otherwise the debug key, which sideloads but differs per machine.
            signingConfig = System.getenv("ANDROID_KEYSTORE")?.takeIf { it.isNotEmpty() }?.let { path ->
                signingConfigs.create("release") {
                    storeFile = file(path)
                    storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotEmpty() } ?: "cobalt"
                    keyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotEmpty() }
                        ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
                }
            } ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time arrived in API 26; Fire OS 6 is API 25.
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("cobalt.screenshots", rootProject.file("docs/screenshots").absolutePath)
            it.maxHeapSize = "2g"
            // One JVM per test class: each app scenario starts the app afresh.
            it.forkEvery = 1
            // Where Robolectric fetches its Android jars, if not its default mirror.
            (findProperty("robolectricRepo") as String?)?.let { url ->
                it.systemProperty("robolectric.dependency.repo.url", url)
            }
        }
    }
    lint {
        // A TV app has no touchscreen and no portrait mode; these checks are about phones.
        disable += setOf("MissingLeanbackLauncher", "ImpliedTouchscreenHardware")
    }
}

dependencies {
    implementation(project(":stalker-client"))
    implementation(project(":profiles"))
    implementation(project(":catalog"))
    implementation(project(":player"))
    // Saving to SAND: the share as a client sees it, and the transfers to it.
    implementation(project(":webdav"))
    implementation(project(":transfers"))
    // Going by a VPS, and its key as a picture for a phone to read off a TV.
    implementation(project(":vps"))
    implementation(libs.zxing.core)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.tv.material)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.media3.ui)
    // Casting from a phone (Google Cast); unused, and never started, on a TV.
    implementation(libs.cast.framework)
    implementation(libs.mediarouter)
    implementation(libs.coil.compose)
    implementation(libs.coroutines.android)
    // What was left part-way, kept on the device as JSON.
    implementation(libs.serialization.json)

    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit4)
    // The walkthrough: the real app under Robolectric, against a portal on
    // MockWebServer, with each screen saved as a picture.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
    // A share that keeps SAND Harbor's contract, for the walkthrough to save to.
    testImplementation(project(":webdav-fake"))
    testImplementation(project(":vps-fake"))
    debugImplementation(libs.compose.ui.test.manifest)
}
