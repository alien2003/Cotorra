import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

// Applied by the pure JVM modules (:core-data, :core-algo; ADR 0002). Fails if the runtime classpath contains androidx.*,
// com.android.* or com.google.android.* artifacts. Taken from NightBaseline :core-algo.
val verifyPureJvmRuntimeClasspath =
    tasks.register("verifyPureJvmRuntimeClasspath") {
        group = "verification"
        description = "Fails if the runtimeClasspath contains androidx.*, com.android.* or com.google.android.* artifacts."

        val modulePath = path
        val forbiddenGroupPrefixes = listOf("androidx.", "com.android.", "com.google.android.")
        val forbiddenExactGroups = listOf("androidx", "com.android", "com.google.android")
        val runtimeModules: Provider<List<String>> =
            configurations
                .named("runtimeClasspath")
                .flatMap { it.incoming.resolutionResult.rootComponent }
                .map { root ->
                    val visited = mutableSetOf<ComponentIdentifier>()
                    val modules = sortedSetOf<String>()
                    val queue = ArrayDeque<ResolvedComponentResult>()
                    queue.add(root)
                    while (queue.isNotEmpty()) {
                        val component = queue.removeFirst()
                        if (!visited.add(component.id)) continue
                        val id = component.id
                        if (id is ModuleComponentIdentifier) modules += "${id.group}:${id.module}:${id.version}"
                        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue.add(it.selected) }
                    }
                    modules.toList()
                }
        inputs.property("runtimeModules", runtimeModules)
        doLast {
            val offending =
                runtimeModules.get().filter { coordinate ->
                    val group = coordinate.substringBefore(':')
                    group in forbiddenExactGroups || forbiddenGroupPrefixes.any { group.startsWith(it) }
                }
            if (offending.isNotEmpty()) {
                throw GradleException("$modulePath runtimeClasspath must be Android-free, found: ${offending.joinToString()}")
            }
        }
    }

tasks.named("test") { dependsOn(verifyPureJvmRuntimeClasspath) }
