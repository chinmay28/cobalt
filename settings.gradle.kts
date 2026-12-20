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

// Dependency direction: app → {catalog, profiles, player} → stalker-client.
include(":stalker-client")
include(":stalker-cli")
include(":profiles")
include(":catalog")
include(":player")
include(":app")
