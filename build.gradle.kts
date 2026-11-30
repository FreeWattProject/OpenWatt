buildscript {
    // The Android Gradle Plugin is only put on the classpath where an Android SDK exists (CI), so a
    // plain JDK is enough to build and test :core and :cli locally. It has to live on the root
    // classpath next to the Kotlin plugin, which needs to see AGP's classes.
    val hasAndroidSdk = System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
    if (hasAndroidSdk) {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            classpath("com.android.tools.build:gradle:8.7.3")
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}
