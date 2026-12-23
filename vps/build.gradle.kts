plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Pure Kotlin: everything fetched from the portals sent by way of a machine
// somewhere else, over SSH, and that machine set up to be gone by. The rules
// are those of server/internal/{route,tunnel,vps}. No Android, so its tests
// run on the plain JVM.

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

// What is installed on the VPS: the server's own source, sent from here, as
// the repository may not be public. Laid out as a checkout, which is what the
// quick start builds.
val packServer by tasks.registering(Tar::class) {
    compression = Compression.GZIP
    archiveFileName.set("server.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("packed/vps"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(rootProject.file("server")) {
        into("server")
        include("cmd/**", "internal/**", "deploy/**", "Makefile", "go.mod", "go.sum", "source.go")
        exclude("**/*_test.go", "**/testdata/**", "internal/webui/test/**", "internal/vpsfake/**", "cmd/fakevps/**")
    }
    from(rootProject.file("scripts/quickstart.sh")) { into("scripts") }
}

sourceSets.main {
    // The scripts run on the VPS are the server's, the same files.
    resources.srcDir(rootProject.file("server/internal/vps/remote"))
    resources.srcDir(packServer.map { layout.buildDirectory.dir("packed").get() })
}

dependencies {
    api(project(":stalker-client"))
    api(libs.coroutines.core)
    api(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.sshj) {
        // Only for reading key files, and eight megabytes of it.
        exclude(group = "org.bouncycastle")
    }

    testImplementation(project(":vps-fake"))
    testImplementation(libs.junit5.api)
    testRuntimeOnly(libs.junit5.engine)
    testRuntimeOnly(libs.junit5.launcher)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // A name that is not plainly at home, for the tests' portal to be at.
    systemProperty("jdk.net.hosts.file", file("src/test/hosts").absolutePath)
}
