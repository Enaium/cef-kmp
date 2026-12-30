pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
}

rootProject.name = "cef-kmp"

include(":cef-kmp")
include(":compose")
include(":compose:samples:visual")
include(":compose:samples:pure")
include(":compencil")
include(":compencil:samples:visual")
include(":compencil:samples:pure")
