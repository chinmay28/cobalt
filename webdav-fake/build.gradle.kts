plugins {
    alias(libs.plugins.kotlin.jvm)
}

// A share to test against: SAND Harbor's upload-in-parts contract, in memory,
// on MockWebServer. Used by the tests of :webdav, :transfers and the app.

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.okhttp.mockwebserver)
}
