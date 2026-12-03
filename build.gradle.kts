import org.gradle.api.artifacts.ProjectDependency

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.compiler) apply false
}

val moduleDependencies = mapOf(
    ":app" to setOf(":core", ":localization", ":designsystem", ":feature:shell", ":feature:clips",
        ":library:local", ":library:offline", ":playback:android", ":provider:yandex", ":headunit:sidebar", ":updater:android"),
    ":core" to emptySet(),
    ":localization" to emptySet(),
    ":designsystem" to setOf(":localization"),
    ":feature:shell" to setOf(":core", ":designsystem", ":localization"),
    ":feature:clips" to setOf(":core", ":designsystem", ":localization", ":provider:yandex"),
    ":library:local" to setOf(":core"),
    ":library:offline" to setOf(":core"),
    ":playback:android" to setOf(":core", ":localization"),
    ":provider:yandex" to setOf(":core"),
    ":headunit:sidebar" to setOf(":designsystem", ":localization"),
    ":updater:android" to emptySet(),
)

val checkModuleDependencies by tasks.registering {
    group = "verification"
    description = "Checks direct Gradle project dependencies against the documented module boundaries."
    doLast {
        @Suppress("UNCHECKED_CAST")
        val violations = inputs.properties.getValue("violations") as List<String>
        check(violations.isEmpty()) { violations.joinToString("\n", prefix = "Invalid module dependencies:\n") }
    }
}

gradle.projectsEvaluated {
    val violations = subprojects.flatMap { module ->
        val allowed = moduleDependencies[module.path]
        // Group-only projects such as :feature have no build plugin or declarations.
        val targets = module.configurations.flatMap { configuration ->
            configuration.dependencies.withType(ProjectDependency::class.java).map { it.path }
        }.toSet()
        when {
            // Android Gradle Plugin declares self-edges for its own variants.
            allowed != null -> (targets - allowed - module.path).map { "${module.path} -> $it" }
            module.childProjects.isNotEmpty() && targets.isEmpty() && !module.buildFile.isFile -> emptyList()
            else -> listOf("${module.path} has no documented dependency rule")
        }
    }.sorted()
    checkModuleDependencies.configure { inputs.property("violations", violations) }
}
