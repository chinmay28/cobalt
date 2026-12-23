plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.cobalt.player"
    compileSdk = 35
    defaultConfig { minSdk = 25 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

kotlin { explicitApi() }

dependencies {
    api(project(":stalker-client"))
    api(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    // Streams by the app's own client, whose connections go the way it says.
    implementation(libs.media3.datasource.okhttp)
    api(libs.okhttp)
    // Audio the TV cannot decode itself (AC-3/E-AC-3 on sticks without it,
    // MP2 on some broadcast feeds), decoded in software, as in SAND TV.
    implementation(libs.media3.ffmpeg)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.turbine)
}
