package io.github.gabeql.spectral

import java.io.Serializable

/**
 * A fully resolved, immutable description of *which* Spectral CLI build a task needs.
 *
 * Instances are plain serializable values with no reference to `Project`, so they can be computed at
 * configuration time, held by a task, and replayed from the configuration cache.
 *
 * Spectral ships as a Node package, so the CLI is installed into an isolated npm prefix owned by
 * this plugin. Nothing is ever read from a globally installed CLI: the package is installed into the
 * plugin's own cache directory and invoked from that prefix's `node_modules/.bin`.
 *
 * @param packageName npm package coordinates, e.g. `@stoplight/spectral-cli`.
 * @param binName the executable name published in the package's `bin` map.
 * @param registryUrl optional registry override for builds that proxy the public registry.
 */
data class SpectralToolSpec(
    val version: String,
    val packageName: String = DEFAULT_PACKAGE,
    val binName: String = DEFAULT_BIN,
    val registryUrl: String? = null,
) : Serializable {

    /** Short, stable tool name; also the first segment of the on-disk cache layout. */
    val toolName: String get() = "spectral"

    /** The exact `pkg@version` coordinate handed to npm. Never a range, never `latest`. */
    val coordinate: String get() = "$packageName@$version"

    /**
     * Cache key uniquely identifying this tool build.
     *
     * Keyed by registry too, so switching mirrors re-resolves rather than reusing old bytes.
     */
    val cacheKey: String
        get() = if (registryUrl == null) {
            "$toolName/$version/node"
        } else {
            "$toolName/$version/node-${Integer.toHexString(registryUrl.hashCode())}"
        }

    companion object {
        private const val serialVersionUID: Long = 1L

        /** The npm package publishing the Spectral CLI. */
        const val DEFAULT_PACKAGE: String = "@stoplight/spectral-cli"

        /** The executable that package publishes in its `bin` map. */
        const val DEFAULT_BIN: String = "spectral"
    }
}
