package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 5.3: iOS `ConnectionManager.sanitizeHost` parity — user-entered host
 * addresses lose scheme, path and embedded port before being stored or
 * compared against the last-successful endpoint.
 */
class HostSanitizerTest {

    @Test
    fun `strips scheme port and path`() {
        assertEquals("10.0.0.5", HostSanitizer.sanitize("http://10.0.0.5:8000/v1/chat"))
    }

    @Test
    fun `strips https scheme and trailing path`() {
        assertEquals("myserver.local", HostSanitizer.sanitize("https://myserver.local/api"))
    }

    @Test
    fun `strips embedded port from bare host`() {
        assertEquals("192.168.1.100", HostSanitizer.sanitize("192.168.1.100:8080"))
    }

    @Test
    fun `bare host passes through unchanged`() {
        assertEquals("100.79.56.51", HostSanitizer.sanitize("100.79.56.51"))
    }

    @Test
    fun `trims surrounding whitespace`() {
        assertEquals("10.0.0.5", HostSanitizer.sanitize("  10.0.0.5  "))
    }

    @Test
    fun `strips trailing slash`() {
        assertEquals("tailscale-host", HostSanitizer.sanitize("tailscale-host/"))
    }

    @Test
    fun `empty input stays empty`() {
        assertEquals("", HostSanitizer.sanitize(""))
        assertEquals("", HostSanitizer.sanitize("   "))
    }
}