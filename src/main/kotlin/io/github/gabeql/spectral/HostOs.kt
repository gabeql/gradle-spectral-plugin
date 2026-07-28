package io.github.gabeql.spectral

import java.util.Locale

/**
 * The host operating system, to the extent the npm install path cares about it.
 *
 * Only Windows needs distinguishing: npm writes three shims for every published binary and the
 * extensionless Bourne script is not launchable by `CreateProcess`, so the `.cmd` must win there.
 * Nothing else in this plugin varies by platform — Spectral is a Node package, identical everywhere.
 */
internal enum class HostOs {
    WINDOWS,
    POSIX,
    ;

    companion object {
        fun current(): HostOs = of(System.getProperty("os.name").orEmpty())

        internal fun of(osName: String): HostOs =
            if (osName.lowercase(Locale.ROOT).startsWith("windows")) WINDOWS else POSIX
    }
}
