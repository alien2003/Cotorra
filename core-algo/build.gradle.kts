// Pure Kotlin/JVM: no Android plugin and no androidx/Android artifacts (ADR 0002; enforced by verifyModuleGraph and
// verifyPureJvmRuntimeClasspath).
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    explicitApi()
}

dependencies {
    // api: the public schedule API takes and returns :core-data types (Alarm, OccurrenceState, Settings, WakeMethod).
    api(project(":core-data"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

apply(from = rootProject.file("gradle/pure-jvm.gradle.kts"))
