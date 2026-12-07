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

// The tools Kotlin/Wasm runs for the web build (see build.gradle.kts) come from
// outside Maven. They live in their own file so the F-Droid recipe can delete it:
// its source scanner rejects any repository it does not know, and the Android
// build never needs them.
val webRepositories = file("gradle/web-repositories.settings.gradle.kts")
if (webRepositories.exists()) apply(from = webRepositories)

rootProject.name = "glosso"

include(":engine")
include(":server")

// The app modules need the Android SDK (and :shared, on Linux, has no other target).
// The server image builds with -Pglosso.android=false and has no SDK, so it leaves
// them out instead of configuring modules it can never build.
if (providers.gradleProperty("glosso.android").orNull?.toBoolean() != false) {
    include(":shared")
    include(":androidApp")
}
