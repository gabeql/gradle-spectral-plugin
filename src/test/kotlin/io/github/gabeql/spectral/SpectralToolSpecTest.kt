package io.github.gabeql.spectral

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class SpectralToolSpecTest {

    @Test
    fun `pins an exact npm coordinate`() {
        val spec = SpectralToolSpec(version = "6.16.2")

        assertEquals("@stoplight/spectral-cli@6.16.2", spec.coordinate)
        assertEquals("spectral/6.16.2/node", spec.cacheKey)
    }

    @Test
    fun `cache key separates versions`() {
        assertNotEquals(
            SpectralToolSpec(version = "6.16.2").cacheKey,
            SpectralToolSpec(version = "6.11.0").cacheKey,
        )
    }

    @Test
    fun `cache key distinguishes registry mirrors`() {
        // Otherwise pointing at a different registry after a cold resolve would silently hand back
        // bytes fetched from the previous one.
        assertNotEquals(
            SpectralToolSpec(version = "6.16.2").cacheKey,
            SpectralToolSpec(version = "6.16.2", registryUrl = "https://npm.example.com").cacheKey,
        )
    }

    @Test
    fun `specs are value types so they compare structurally as task state`() {
        // Gradle fingerprints values by equality; identity-based equals would defeat up-to-date
        // checks and configuration-cache reuse entirely.
        assertEquals(SpectralToolSpec(version = "6.16.2"), SpectralToolSpec(version = "6.16.2"))
        assertEquals(
            SpectralToolSpec(version = "6.16.2").hashCode(),
            SpectralToolSpec(version = "6.16.2").hashCode(),
        )
    }
}
