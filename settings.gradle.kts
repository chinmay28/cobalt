pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "cobalt"

// Dependency direction: app → {catalog, profiles, player, transfers, vps} → stalker-client;
// transfers → webdav. webdav-fake and vps-fake are a share and a
// VPS to test against.
include(":stalker-client")
include(":webdav")
include(":webdav-fake")
include(":transfers")
include(":stalker-cli")
include(":vps")
include(":vps-fake")
include(":profiles")
include(":catalog")
include(":player")
include(":app")
