pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // toolchain auto-provisioning: lets the daemon-JVM criteria
    // (gradle/gradle-daemon-jvm.properties) find/download the required JDK
    // even when JAVA_HOME points at a newer one
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "mg4planner"
include(":app")
