package io.github.gabeql.spectral

import org.gradle.api.Plugin
import org.gradle.api.Project
import java.io.File

/**
 * Registers the `spectralLint` task and wires it into `check`.
 *
 * Applying the plugin is enough to get a cacheable, up-to-date-aware Spectral lint with a pinned CLI
 * version; the only thing a build must supply is which files to lint.
 *
 * Everything here runs at configuration time and resolves `Project`-derived values into plain
 * providers, so nothing leaks a `Project` reference into task state.
 */
class SpectralPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        // `base` contributes the `check` lifecycle task this plugin hangs off.
        project.pluginManager.apply("base")

        val extension = project.extensions.create(EXTENSION_NAME, SpectralExtension::class.java)
        // Conventions are applied eagerly, at plugin-apply time, so the extension reports its own
        // defaults to any build logic that reads it before the lint task is realized.
        extension.toolVersion.convention(DEFAULT_TOOL_VERSION)
        extension.failOnError.convention(true)
        extension.failSeverity.convention("error")
        extension.additionalArguments.convention(emptyList<String>())
        extension.reportFormat.convention("json")

        // Using the Gradle user home (rather than the project `build/` directory) means the CLI is
        // installed once per machine and survives `clean`. Captured as a plain value here so no
        // `Project` reference reaches the execution phase.
        val gradleUserHome = project.gradle.gradleUserHomeDir
        val cacheDir = project.providers.provider {
            File(gradleUserHome, SpectralToolResolver.CACHE_DIR_NAME)
        }
        val offline = project.gradle.startParameter.isOffline
        val offlineFlag = project.providers.provider { offline }

        // Whether the build named any spec sources at all, captured lazily so it reflects the final
        // configured state. Distinguishes "no specs configured" from "configured but matched
        // nothing", which the task treats very differently.
        val specsDeclared = project.provider { !extension.inputSpecs.from.isEmpty() }

        val defaultRuleset = project.tasks.register(
            DEFAULT_RULESET_TASK_NAME,
            GenerateDefaultRulesetTask::class.java,
        ) { task ->
            task.extendsRuleset.convention("spectral:oas")
            task.outputFile.convention(
                project.layout.buildDirectory.file("spectral/default-ruleset.yaml"),
            )
        }

        val lint = project.tasks.register(TASK_NAME, SpectralLintTask::class.java) { task ->
            task.inputSpecs.from(extension.inputSpecs)
            task.specsConfigured.set(specsDeclared)
            // Fall back to the generated ruleset only when the build supplies none. `orElse` keeps
            // this lazy, so the generator's output is not queried unless it is actually needed.
            task.ruleset.set(extension.ruleset.orElse(defaultRuleset.flatMap { it.outputFile }))
            task.toolVersion.set(extension.toolVersion)
            task.failOnError.set(extension.failOnError)
            task.failSeverity.set(extension.failSeverity)
            task.additionalArguments.set(extension.additionalArguments)
            task.reportFormat.set(extension.reportFormat)
            task.registryUrl.set(extension.registryUrl)
            task.reportFile.convention(
                project.layout.buildDirectory.file(
                    extension.reportFormat.map { format -> "reports/spectral/report.$format" },
                ),
            )
            task.toolCacheDirectory.set(project.layout.dir(cacheDir))
            task.offline.set(offlineFlag)
        }

        // `check` comes from the `base` plugin (which `java-base` and `java` both apply). Hooking
        // `base` alone therefore covers every case, and doing it lazily means plugin application
        // order does not matter. That is the whole point of shipping a plugin: `./gradlew check`
        // lints the API with no extra wiring in the consuming build.
        project.pluginManager.withPlugin("base") {
            project.tasks.named("check").configure { it.dependsOn(lint) }
        }
    }

    companion object {
        const val EXTENSION_NAME: String = "spectral"
        const val TASK_NAME: String = "spectralLint"
        const val DEFAULT_RULESET_TASK_NAME: String = "spectralDefaultRuleset"

        /** Pinned Spectral CLI version verified against this plugin release. */
        const val DEFAULT_TOOL_VERSION: String = "6.16.2"
    }
}
