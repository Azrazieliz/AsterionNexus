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

rootProject.name = "AsterionNexus"
include(":app")

include(":fusion", ":rounder")

// Reuse the pinned specialist workflow/data and generic media/geometry code.
// The donor Android app and its historical learned-model runtimes are excluded.
include(":creation", ":sound-core", ":writer-core", ":foundry-core")
for (module in listOf("creation", "sound-core", "writer-core", "foundry-core")) {
    project(":$module").projectDir = file("vendor/astra/$module")
}
// The original creation build assumes Astra is the Gradle root. Keep its
// actual sources unchanged and adapt only its source/resource locations.
project(":creation").projectDir = file("astra/creation")
project(":writer-core").projectDir = file("astra/writer-core")
