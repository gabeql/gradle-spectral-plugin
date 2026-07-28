package io.github.gabeql.spectral

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/**
 * DSL for the Spectral plugin.
 *
 * ```kotlin
 * spectral {
 *     inputSpecs.from("src/main/openapi/api.yaml")
 *     ruleset.set(layout.projectDirectory.file(".spectral.yaml"))
 *     toolVersion.set("6.16.2")
 *     failOnError.set(true)
 * }
 * ```
 */
interface SpectralExtension {

    /**
     * API description documents to lint.
     *
     * ```kotlin
     * inputSpecs.from("src/main/openapi/api.yaml")
     * ```
     */
    val inputSpecs: ConfigurableFileCollection

    /**
     * Optional ruleset file governing which rules run.
     *
     * When omitted the plugin generates one extending `spectral:oas`, because Spectral has no
     * implicit default and exits without linting anything if it is given no ruleset.
     */
    val ruleset: RegularFileProperty

    /** Pinned Spectral CLI version. Defaults to a version verified against this plugin release. */
    val toolVersion: Property<String>

    /** Whether violations fail the build. Defaults to `true`. */
    val failOnError: Property<Boolean>

    /** Severity at or above which a finding counts as a failure. Defaults to `error`. */
    val failSeverity: Property<String>

    /** Extra arguments appended verbatim to the CLI invocation. */
    val additionalArguments: ListProperty<String>

    /**
     * Output format for the generated report file.
     *
     * Defaults to `json`, which keeps the declared output machine-readable and therefore useful as a
     * build-cache artifact. Console output is separate and always human-readable.
     */
    val reportFormat: Property<String>

    /** Optional npm registry override, for builds that proxy the public registry. */
    val registryUrl: Property<String>
}
