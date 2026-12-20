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

// Dependency direction: app → {catalog, profiles, player, transfers} → stalker-client;
// transfers → webdav. webdav-fake is a share to test against.
include(":stalker-client")
include(":webdav")
include(":webdav-fake")
include(":transfers")
include(":stalker-cli")
include(":profiles")
include(":catalog")
include(":player")
include(":app")
