package io.github.gabeql.spectral

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * Lints OpenAPI/AsyncAPI documents with the Spectral CLI.
 *
 * What this buys over a hand-written `Exec` task:
 *  - **Up-to-date checks and build caching.** Inputs (spec files, ruleset, tool version, CLI flags)
 *    and the output report are declared, so an unchanged lint is skipped entirely and a previously
 *    computed report can be pulled from the build cache.
 *  - **Configuration-cache safety.** No `Project` reference survives into the execution phase; the
 *    task holds only `Property`/`FileCollection` values and an injected [ExecOperations].
 *  - **Pinned tooling.** Spectral is distributed as a Node package, so the CLI is installed through
 *    npm into a private prefix inside the shared tool cache. A globally installed `spectral` is
 *    never used, and there is no fallback to `PATH`.
 */
@CacheableTask
abstract class SpectralLintTask : DefaultTask() {

    /**
     * API description documents to lint.
     *
     * Uses [PathSensitivity.RELATIVE] so that moving a checkout does not invalidate the cache.
     *
     * Deliberately **not** `@SkipWhenEmpty`: for a verification task wired into `check`, "matched no
     * files" is the signature of a mistyped path, and skipping would turn that into a silently green
     * build that lints nothing. See [specsConfigured] for how the genuinely-unconfigured case is
     * kept painless.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputSpecs: ConfigurableFileCollection

    /**
     * Whether the build actually declared any spec sources.
     *
     * Lets the task tell "this project has no API specs, so there is nothing to do" apart from
     * "specs were configured but the path matched nothing", and fail only on the latter.
     */
    @get:Internal
    abstract val specsConfigured: Property<Boolean>

    /**
     * Ruleset file passed to `--ruleset`. Declared as an input so editing rules re-runs the lint.
     *
     * Always present: the plugin generates a default extending `spectral:oas` when the build
     * supplies none, because Spectral exits without linting anything if given no ruleset.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val ruleset: RegularFileProperty

    /** Pinned CLI version. An input: bumping the tool must invalidate previous results. */
    @get:Input
    abstract val toolVersion: Property<String>

    /** Whether findings at or above the fail severity should fail the build. */
    @get:Input
    abstract val failOnError: Property<Boolean>

    /** Severity at which a finding is considered a failure. */
    @get:Input
    abstract val failSeverity: Property<String>

    /** Extra CLI arguments appended verbatim. An input so flag changes invalidate the cache. */
    @get:Input
    abstract val additionalArguments: ListProperty<String>

    /** Report format passed to `--format`. */
    @get:Input
    abstract val reportFormat: Property<String>

    /**
     * Optional npm registry override.
     *
     * [Internal]: an organisation's registry mirror decides *where* the pinned package is fetched
     * from, not *what* the lint concludes. Fingerprinting it would partition the build cache per
     * organisation while producing byte-identical results.
     */
    @get:Internal
    abstract val registryUrl: Property<String>

    /**
     * Machine-readable report.
     *
     * Declaring an [OutputFile] is what makes the task cacheable: without a declared output Gradle
     * has nothing to store, and the task would re-run on every build.
     */
    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    /**
     * Root of the shared tool cache, normally under the Gradle user home.
     *
     * [Internal] because the cache location is machine-specific: including it as an input would
     * make build-cache entries non-portable between machines.
     */
    @get:Internal
    abstract val toolCacheDirectory: DirectoryProperty

    /** Mirrors Gradle's `--offline` flag; resolved at configuration time. */
    @get:Internal
    abstract val offline: Property<Boolean>

    @get:Inject
    protected abstract val execOperations: ExecOperations

    /**
     * The CLI build to acquire.
     *
     * [Internal], because the spec carries site-specific detail: an npm registry mirror decides
     * *where the bytes come from*, not *what the lint concludes*, so fingerprinting it would
     * partition the build cache by organisation for no correctness benefit. [toolIdentity] carries
     * the part that genuinely affects the result.
     */
    @get:Internal
    val toolSpec: Provider<SpectralToolSpec>
        get() = toolVersion.map { version ->
            SpectralToolSpec(version = version, registryUrl = registryUrl.orNull)
        }

    /**
     * Portable identity of the pinned tool: name and version only.
     *
     * This is the input that must invalidate results, and it is identical on every machine, so a
     * report produced on CI (Linux) is reusable by a developer on macOS.
     */
    @get:Input
    protected val toolIdentity: Provider<String>
        get() = toolSpec.map { "${it.toolName}/${it.version}" }

    init {
        description = "Lints API description files with Spectral."
        group = "verification"
    }

    @TaskAction
    fun lint() {
        val report = reportFile.get().asFile
        report.parentFile?.mkdirs()
        // Clear any stale report first, so every exit path below leaves the declared @OutputFile
        // present and no run can inherit the previous run's results.
        report.writeText("")

        // `inputSpecs` may contain directories (`from("api")` is a natural thing to write), so
        // resolve to the actual files rather than discarding non-files.
        val specs = inputSpecs.asFileTree.files.filter { it.isFile }.sortedBy { it.absolutePath }
        if (specs.isEmpty()) {
            check(!specsConfigured.getOrElse(false)) {
                "No API description files matched the configured inputs, so nothing was linted. " +
                    "Check the paths given to `inputSpecs`; a lint task that silently verifies " +
                    "nothing is worse than one that fails."
            }
            logger.lifecycle("No API description files configured; nothing to lint.")
            return
        }

        val resolver = SpectralToolResolver(toolCacheDirectory.get().asFile)
        val executable = resolver.resolve(toolSpec.get(), offline = offline.getOrElse(false))

        val commandLine = mutableListOf(executable.absolutePath, "lint")
        specs.forEach { commandLine += it.absolutePath }
        commandLine += listOf("--ruleset", ruleset.get().asFile.absolutePath)
        commandLine += listOf("--format", reportFormat.get())
        commandLine += listOf("--output", report.absolutePath)
        commandLine += listOf("--fail-severity", failSeverity.get())
        commandLine += additionalArguments.get()
        logger.info("Running: {}", commandLine.joinToString(" "))

        val stdout = ByteArrayOutputStream()
        val result = execOperations.exec {
            it.commandLine(commandLine)
            it.standardOutput = stdout
            it.errorOutput = stdout
            it.isIgnoreExitValue = true
        }

        val output = stdout.toString(Charsets.UTF_8.name())
        // A declared @OutputFile must exist for Gradle to consider the result cacheable, even when
        // Spectral chose to write nothing (for example a clean run that emits no findings).
        if (!report.isFile) {
            report.writeText("")
        }

        // Spectral exits `0` when clean, `1` when findings reach the fail severity, and `2` on a
        // usage or parse error. Only `2` is a genuine tool failure; treating it as a lint finding
        // would let a crash pass as a mere warning whenever `failOnError` is disabled.
        when (result.exitValue) {
            0 -> {
                if (output.isNotBlank()) logger.info(output.trim())
                logger.lifecycle("Spectral found no violations in ${specs.size} file(s).")
            }

            1 -> {
                if (output.isNotBlank()) logger.lifecycle(output.trim())
                val message = "Spectral reported violations at or above severity " +
                    "'${failSeverity.get()}'. Report: ${report.absolutePath}"
                if (failOnError.get()) {
                    throw GradleException(message)
                }
                logger.warn("$message (failOnError is disabled)")
            }

            else -> throw GradleException(
                "Spectral failed to run (exit ${result.exitValue}): could not process the input " +
                    "documents.\n" + output.trim(),
            )
        }
    }
}
