pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // libsignal releases after 0.86.5 are published here only, not on Maven Central.
        maven("https://build-artifacts.signal.org/libraries/maven/") {
            content { includeGroupByRegex("org\\.signal.*") }
        }
    }
}
rootProject.name = "still"
include(":app", ":still-ui", ":signal-bridge")
// The building blocks of every screen, a git submodule: https://github.com/Serigalan/kompakt-kit
include(":kit")
project(":kit").projectDir = file("kompakt-kit/kit")
