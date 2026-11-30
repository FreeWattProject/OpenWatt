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
    }
}

rootProject.name = "openjoule"

include(":core", ":cli", ":desktop")

// The Android app is only built where an Android SDK exists (GitHub Actions).
// Local development of core/cli needs nothing but a JDK.
// Must match the check in the root build.gradle.kts buildscript block.
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
if (hasAndroidSdk) include(":app")
