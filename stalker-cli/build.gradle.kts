plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

// A smoke test against a real portal, from a terminal:
//   ./gradlew :stalker-cli:run --args="http://portal.example/c/ 00:1A:79:12:34:56"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

application {
    mainClass.set("io.cobalt.cli.MainKt")
}

dependencies {
    implementation(project(":stalker-client"))
}
