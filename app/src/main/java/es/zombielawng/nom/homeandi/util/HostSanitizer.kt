package es.zombielawng.nom.homeandi.util

import java.net.URL

/**
 * Phase 5.3: Kotlin port of iOS `ConnectionManager.sanitizeHost` — strips a
 * scheme (http://, https://), any path, and an embedded port from a
 * user-entered host address, leaving a bare hostname or IP (IPv6 literals
 * keep their bracket-free form, e.g. "::1").
 */
object HostSanitizer {

    fun sanitize(host: String): String {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) return ""

        // Prefer real URL parsing (handles IPv6 brackets, userinfo, etc.).
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        runCatching { URL(withScheme) }
            .map { it.host }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        // Manual fallback mirroring the iOS string surgery.
        var cleaned = trimmed
        val schemeEnd = cleaned.indexOf("://")
        if (schemeEnd >= 0) cleaned = cleaned.substring(schemeEnd + 3)
        val slash = cleaned.indexOf('/')
        if (slash >= 0) cleaned = cleaned.substring(0, slash)
        val colon = cleaned.indexOf(':')
        if (colon >= 0) cleaned = cleaned.substring(0, colon)
        return cleaned
    }
}