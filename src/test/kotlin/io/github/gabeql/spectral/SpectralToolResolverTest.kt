package io.github.gabeql.spectral

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Covers the cache-layout and offline behaviour of the resolver without running npm.
 *
 * The install path itself needs a real registry and is exercised by the TestKit functional tests.
 */
class SpectralToolResolverTest {

    @TempDir
    lateinit var cacheRoot: File

    private val spec = SpectralToolSpec(version = "6.16.2")

    @Test
    fun `offline mode fails with an actionable message when the cache is cold`() {
        val error = assertThrows<SpectralToolException> {
            SpectralToolResolver(cacheRoot).resolve(spec, offline = true)
        }

        assertTrue(error.message!!.contains("offline"), "Got: ${error.message}")
        assertTrue(
            error.message!!.contains("spectral/6.16.2/node"),
            "The message should name the cache entry it looked for. Got: ${error.message}",
        )
    }

    @Test
    fun `a warm cache entry is served without invoking npm`() {
        // Modelled by hand: a completed install is a `node_modules/.bin` shim plus the marker that
        // is only written once everything else is in place.
        val installDir = File(cacheRoot, spec.cacheKey)
        val shim = File(installDir, "node_modules/.bin/spectral")
        shim.parentFile.mkdirs()
        shim.writeText("#!/bin/sh\necho spectral\n")
        File(installDir, ".install-complete").writeText("spectral 6.16.2\n")

        val resolved = SpectralToolResolver(cacheRoot).resolve(spec, offline = true)

        assertEquals(shim, resolved)
    }

    @Test
    fun `an install without its marker is not mistaken for a cache hit`() {
        // The marker is written last precisely so an interrupted install cannot look complete. If it
        // is missing, offline resolution must fail rather than hand back a half-installed prefix.
        val installDir = File(cacheRoot, spec.cacheKey)
        val shim = File(installDir, "node_modules/.bin/spectral")
        shim.parentFile.mkdirs()
        shim.writeText("#!/bin/sh\n")

        assertThrows<SpectralToolException> {
            SpectralToolResolver(cacheRoot).resolve(spec, offline = true)
        }
    }
}
