pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            name = "JitPack"
            url = uri("https://jitpack.io")
        }
    }
}

rootProject.name = "light-organic-maps"

includeBuild("plugin")

include(":lint-rules")

include(":sdk:shared")

include(":sdk:ui")

include(":sdk:client")

include(":tool")

// Organic Maps Android SDK (third_party/organicmaps): the offline map renderer,
// search, downloads, and routing backend used by the Light Maps tool. These are
// local library modules so the Light SDK's external-dependency allowlist only
// sees the tool's own declarations.
include(":om")
project(":om").projectDir = file("third_party/organicmaps")
include(":om:location-core")
project(":om:location-core").projectDir = file("third_party/organicmaps/location")
include(":om:sdk")
project(":om:sdk").projectDir = file("third_party/organicmaps/sdk")
include(":om:world")
project(":om:world").projectDir = file("third_party/organicmaps/world")

// Wraps the Organic Maps SDK for the tool. Keeping Android/Organic Maps types
// in a library module lets the tool itself stay inside the Light SDK sandbox
// (the Light SDK's source policy forbids importing android.content.Context).
include(":maps-backend")
