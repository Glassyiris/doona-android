pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        // Maven Central through Google's mirror first: CI runners are often refused by Maven Central with 429.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // JDK download URLs for gradle/gradle-daemon-jvm.properties (updateDaemonJvm).
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Maven Central through Google's mirror first: CI runners are often refused by Maven Central with 429.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "doona-android"
include(":app")
include(":icons")
include(":flags")
include(":benchmark")
include(":baselineprofile")
