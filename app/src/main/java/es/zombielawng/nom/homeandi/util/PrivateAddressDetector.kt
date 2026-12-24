package es.zombielawng.nom.homeandi.util

/**
 * Pure-Kotlin port of iOS `ConnectionManager.isPrivateOrLocalAddress`.
 *
 * Used to decide whether a Bearer token may travel over cleartext HTTP:
 * loopback / LAN / Tailscale / link-local / mDNS destinations are trusted,
 * anything else is treated as untrusted (Phase 1.4).
 *
 * Accepts bare hosts, `host:port`, and full URLs. Recognizes:
 *  - `localhost`, `127.0.0.0/8`, `::1`
 *  - `10.0.0.0/8`, `192.168.0.0/16`, `172.16.0.0/12`
 *  - `100.64.0.0/10` (Tailscale CGNAT)
 *  - `169.254.0.0/16` (link-local)
 *  - unqualified names and `.local` mDNS names
 *  - IPv6 loopback, ULA (`fc00::/7`) and link-local (`fe80::/10`)
 *
 * Deliberate deviations from the iOS original:
 *  - empty input is rejected (fail closed) instead of trusted;
 *  - bare IPv6 literals are classified as IPv6 before any port stripping,
 *    so a public address such as `2606:4700::1` is never mistaken for an
 *    unqualified local name.
 */
object PrivateAddressDetector {

    fun isPrivateOrLocalAddress(host: String): Boolean {
        val trimmed = host.trim().lowercase()
        if (trimmed.isEmpty()) return false
        if (trimmed == "localhost") return true

        // Strip scheme and path.
        var hostOnly = trimmed
        val schemeEnd = hostOnly.indexOf("://")
        if (schemeEnd >= 0) hostOnly = hostOnly.substring(schemeEnd + 3)
        val slash = hostOnly.indexOf('/')
        if (slash >= 0) hostOnly = hostOnly.substring(0, slash)

        if (hostOnly.startsWith("[")) {
            // Bracketed IPv6 literal, optionally with :port after the ']'.
            val close = hostOnly.indexOf(']')
            if (close >= 0) hostOnly = hostOnly.substring(1, close)
            return isPrivateIpv6(hostOnly)
        }
        if (hostOnly.contains('.')) {
            // IPv4 literal or hostname; strip :port if present.
            val colon = hostOnly.indexOf(':')
            if (colon >= 0) hostOnly = hostOnly.substring(0, colon)
        } else if (hostOnly.contains(':')) {
            // Bare IPv6 literal (unbracketed, no port to strip).
            return isPrivateIpv6(hostOnly)
        }

        // Unqualified local domain (e.g. "macbook.local" or "myhost")
        if (hostOnly.endsWith(".local") || !hostOnly.contains('.')) return true

        // Private IPv4 ranges and Tailscale CGNAT (100.64.0.0/10)
        val parts = hostOnly.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 127) return true                      // 127.0.0.0/8 loopback
            if (a == 10) return true                       // 10.0.0.0/8 private
            if (a == 192 && b == 168) return true          // 192.168.0.0/16 private
            if (a == 172 && b in 16..31) return true       // 172.16.0.0/12 private
            if (a == 100 && b in 64..127) return true      // 100.64.0.0/10 CGNAT
            if (a == 169 && b == 254) return true          // 169.254.0.0/16 link-local
            return false                                   // explicit public IPv4
        }

        return false
    }

    private fun isPrivateIpv6(host: String): Boolean {
        if (host == "::1") return true                     // loopback
        // Link-local fe80::/10 and ULA fc00::/7
        return host.startsWith("fe80") || host.startsWith("fc") || host.startsWith("fd")
    }
}