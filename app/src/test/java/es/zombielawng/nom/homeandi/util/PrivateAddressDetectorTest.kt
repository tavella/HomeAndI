package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateAddressDetectorTest {

    @Test
    fun `recognizes loopback addresses`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("localhost"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("127.0.0.1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("127.0.0.1:8000"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("127.5.5.5"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("::1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("[::1]:8000"))
    }

    @Test
    fun `recognizes private IPv4 ranges`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("10.0.2.2"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("10.255.255.255"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("192.168.50.28"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("172.16.0.1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("172.31.255.255"))
    }

    @Test
    fun `recognizes Tailscale CGNAT range`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("100.64.0.1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("100.79.56.51"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("100.127.255.255"))
    }

    @Test
    fun `recognizes link-local IPv4`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("169.254.10.10"))
    }

    @Test
    fun `recognizes unqualified and mDNS names`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("myhost"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("macbook.local"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("dozer.local:8000"))
    }

    @Test
    fun `recognizes IPv6 ULA and link-local`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("fd00::1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("fc00::1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("fe80::1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("[fe80::1%wlan0]:8000"))
    }

    @Test
    fun `accepts full URLs and strips scheme path port`() {
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("http://192.168.1.5:8000/v1"))
        assertTrue(PrivateAddressDetector.isPrivateOrLocalAddress("https://10.0.0.1/"))
    }

    @Test
    fun `rejects public addresses and empty input`() {
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress(""))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("8.8.8.8"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("example.com"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("api.openai.com:443"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("172.32.0.1"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("100.128.0.1"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("11.0.0.1"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("2606:4700::1"))
    }

    @Test
    fun `rejects non-numeric junk that looks like IPv4`() {
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("10.0.0.x"))
        assertFalse(PrivateAddressDetector.isPrivateOrLocalAddress("999.999.999.999"))
    }
}