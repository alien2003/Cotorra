import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    base
    alias(libs.plugins.android.application) apply false
    // Declaring the Kotlin plugins here puts KGP on the shared build classpath, which upgrades the KGP runtime dependency
    // of AGP 9's built-in Kotlin.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

val ktlintVersion: String = libs.versions.ktlint.get()
val detektVersion: String = libs.versions.detekt.get()
val detektKotlinVersion: String = libs.versions.detektKotlin.get()
val jvmTargetVersion: String = libs.versions.jvmTarget.get()
val detektConfigFile = layout.projectDirectory.file("config/detekt/detekt.yml")
val detektPublicApiConfigFile = layout.projectDirectory.file("config/detekt/public-api.yml")

allprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    extensions.configure<KtlintExtension> {
        version.set(ktlintVersion)
        android.set(false)
        filter {
            exclude { element -> element.file.invariantSeparatorsPath.contains("/build/") }
        }
    }
}

subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")
    extensions.configure<DetektExtension> {
        toolVersion = detektVersion
        buildUponDefaultConfig = true
        allRules = false
        parallel = true
        config.setFrom(detektConfigFile)
        source.setFrom(files("src"))
        if (path in listOf(":core-algo", ":core-data")) {
            // The public API of the pure modules must carry KDoc (Undocumented* rules on src/main).
            config.setFrom(detektConfigFile, detektPublicApiConfigFile)
        }
    }
    tasks.withType<Detekt>().configureEach {
        // detekt 1.23.8 knows JVM targets up to 22.
        jvmTarget = jvmTargetVersion
        reports {
            html.required.set(true)
            xml.required.set(true)
            sarif.required.set(false)
            txt.required.set(false)
            md.required.set(false)
        }
    }
    // detekt 1.23.8 embeds the Kotlin 2.0.21 compiler; keep its tool classpath on exactly that version even though the
    // build itself uses a newer Kotlin (detekt's "Gradle runtime dependencies" section).
    configurations.matching { it.name == "detekt" }.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin") {
                useVersion(detektKotlinVersion)
            }
        }
    }
}

/*
 * Module-graph guard (ADR 0002). Allowed project-dependency edges; anything else fails the build:
 *   core-data -> (nothing)
 *   core-algo -> core-data
 *   algo-cli -> core-algo, core-data
 *   wear -> core-algo, core-data
 *   phone -> core-algo, core-data
 *   spike-wear -> (nothing)
 *   spike-phone -> (nothing)
 * It also asserts that :core-data and :core-algo apply no Android Gradle plugin. The runtime-classpath purity of the
 * pure modules is verified by their own verifyPureJvmRuntimeClasspath tasks.
 */
val pureModules = listOf(":core-data", ":core-algo")
val verifyModuleGraph =
    tasks.register("verifyModuleGraph") {
        group = "verification"
        description =
            "Verifies project-dependency edges against the allowed module graph and that the pure modules are not Android modules."

        val allowedEdges: Map<String, List<String>> =
            mapOf(
                ":core-data" to emptyList(),
                ":core-algo" to listOf(":core-data"),
                ":algo-cli" to listOf(":core-algo", ":core-data"),
                ":wear" to listOf(":core-algo", ":core-data"),
                ":phone" to listOf(":core-algo", ":core-data"),
                ":spike-wear" to emptyList(),
                ":spike-phone" to emptyList(),
            )
        val androidPluginIds =
            listOf(
                "com.android.application",
                "com.android.library",
                "com.android.base",
                "com.android.test",
                "com.android.dynamic-feature",
                "com.android.kotlin.multiplatform.library",
                "com.android.built-in-kotlin",
                "com.android.lint",
            )
        val allProjects = rootProject.subprojects.toList()
        val pure = pureModules.map { project(it) }

        val actualEdges: Provider<Map<String, List<String>>> =
            provider {
                allProjects.associate { p ->
                    val edges =
                        p.configurations
                            .flatMap { configuration ->
                                configuration.dependencies.withType(ProjectDependency::class.java).map { it.path }
                            }.filter { it != p.path }
                            .distinct()
                            .sorted()
                    p.path to edges
                }
            }
        val pureAndroidPlugins: Provider<List<String>> =
            provider {
                pure
                    .flatMap { p ->
                        val byId = androidPluginIds.filter { p.pluginManager.hasPlugin(it) }
                        val byClass = p.plugins.map { it.javaClass.name }.filter { it.startsWith("com.android.") }
                        (byId + byClass).distinct().map { "${p.path}: $it" }
                    }.sorted()
            }
        val report = layout.buildDirectory.file("reports/module-graph/edges.txt")

        inputs.property("allowedEdges", allowedEdges)
        inputs.property("actualEdges", actualEdges)
        inputs.property("pureAndroidPlugins", pureAndroidPlugins)
        outputs.file(report)

        doLast {
            val actual = actualEdges.get()
            val problems = mutableListOf<String>()
            actual.forEach { (from, targets) ->
                val allowed = allowedEdges[from]
                if (allowed == null) {
                    problems += "$from is not listed in the allowed module graph (root build.gradle.kts)"
                } else {
                    targets.filterNot { it in allowed }.forEach { to -> problems += "forbidden project dependency $from -> $to" }
                }
            }
            pureAndroidPlugins.get().forEach { problems += "pure module applies an Android plugin: $it" }

            val reportFile = report.get().asFile
            reportFile.parentFile.mkdirs()
            reportFile.writeText(
                buildString {
                    actual.toSortedMap().forEach { (from, targets) -> appendLine("$from -> ${targets.joinToString(", ")}") }
                    if (problems.isNotEmpty()) {
                        appendLine()
                        problems.forEach { appendLine("PROBLEM: $it") }
                    }
                },
            )
            if (problems.isNotEmpty()) {
                throw GradleException("Module graph check failed:\n" + problems.joinToString("\n") { "  - $it" })
            }
        }
    }

tasks.named("check") { dependsOn(verifyModuleGraph) }
