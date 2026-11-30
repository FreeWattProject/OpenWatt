plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
    // -Dstudy=true runs the printed calibration studies (see CalorimetryStudy).
    for (k in listOf("study", "only", "truths", "food", "generate")) System.getProperty(k)?.let { systemProperty(k, it) }
    testLogging { showStandardStreams = System.getProperty("study") == "true" }
}
