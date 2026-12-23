plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// A VPS to test against: a real SSH server that takes the scripts Cobalt TV runs
// on one, and a Cobalt for it to "install". Used by the tests of :vps and the app.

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
    implementation(libs.sshd.core)
    implementation(libs.serialization.json)
}
