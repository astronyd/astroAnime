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

rootProject.name = "astroAnime"

include(":core")
include(":database")
include(":network")
include(":providers")
include(":player")
include(":designsystem")
include(":mobile")
include(":tv")
