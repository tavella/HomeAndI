package es.zombielawng.nom.homeandi.data.mcp

import android.net.Uri
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 8.3: per-endpoint self-signed TLS trust registry (iOS
 * `MCPSelfSignedTLSURLProtocol` parity). Android has no URLProtocol hook, so
 * the trust decision is consumed by [McpClientManager] when it builds a
 * per-server OkHttpClient with a scoped TrustManager — the global default
 * SSL context is never touched, so untrusted endpoints keep full validation.
 *
 * Keys are `host:port` with a lowercased host and the effective port
 * (443 for https, 80 for http) — identical to the iOS `endpointKey`.
 */
object SelfSignedTrustRegistry {

    private val trustedEndpoints: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun registerTrustedEndpoint(url: Uri) {
        val host = url.host ?: return
        if (host.isEmpty()) return
        trustedEndpoints.add(endpointKey(host, effectivePort(url)))
    }

    fun unregisterTrustedEndpoint(url: Uri) {
        val host = url.host ?: return
        if (host.isEmpty()) return
        trustedEndpoints.remove(endpointKey(host, effectivePort(url)))
    }

    fun isTrusted(url: Uri?): Boolean {
        if (url == null) return false
        val host = url.host ?: return false
        if (host.isEmpty()) return false
        return isTrusted(host, effectivePort(url))
    }

    fun isTrusted(host: String, port: Int): Boolean {
        val resolvedPort = if (port > 0) port else 443
        return trustedEndpoints.contains(endpointKey(host, resolvedPort))
    }

    /** Test hook: drop every registration between cases. */
    fun clear() = trustedEndpoints.clear()

    private fun endpointKey(host: String, port: Int): String =
        "${host.trim().lowercase(Locale.US)}:$port"

    private fun effectivePort(url: Uri): Int {
        val explicit = url.port
        if (explicit != -1) return explicit
        return if (url.scheme?.lowercase(Locale.US) == "https") 443 else 80
    }
}
