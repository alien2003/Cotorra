// Offline runs of :core-algo over synthetic nights, Walch-derived feature files and night logs. JVM only.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

application {
    mainClass.set("io.github.alien2003.cotorra.cli.MainKt")
    applicationName = "algo-cli"
}

dependencies {
    implementation(project(":core-algo"))
    implementation(project(":core-data"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // No tests yet in stage 0; the module gets them with the first CLI command (stage 2).
    failOnNoDiscoveredTests = false
}
