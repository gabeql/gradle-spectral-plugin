package io.github.gabeql.spectral

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostOsTest {

    @Test
    fun `recognises windows so the cmd shim can win over the bourne script`() {
        assertEquals(HostOs.WINDOWS, HostOs.of("Windows 11"))
        assertEquals(HostOs.WINDOWS, HostOs.of("windows server 2022"))
    }

    @Test
    fun `treats everything else as posix`() {
        assertEquals(HostOs.POSIX, HostOs.of("Mac OS X"))
        assertEquals(HostOs.POSIX, HostOs.of("Linux"))
        // An unknown OS is still fine: Spectral is a Node package and behaves identically.
        assertEquals(HostOs.POSIX, HostOs.of("SunOS"))
    }
}
