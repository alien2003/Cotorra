// Pure Kotlin/JVM: no Android plugin and no androidx/Android artifacts (ADR 0002; enforced by verifyModuleGraph and
// verifyPureJvmRuntimeClasspath).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    explicitApi()
}

dependencies {
    // api: the public model exposes kotlinx-serialization types (serializers, JsonObject in the night-log header).
    api(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

apply(from = rootProject.file("gradle/pure-jvm.gradle.kts"))
