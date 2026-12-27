package es.zombielawng.nom.homeandi.data.mcp

import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import java.net.Socket

/**
 * Phase 8.3: per-endpoint self-signed TLS trust (iOS `MCPSelfSignedTLSURLProtocol`
 * parity). Android has no URLProtocol hook, so trust is scoped to a single
 * OkHttpClient built by [McpClientManager] — the global default SSL context is
 * never touched, so untrusted endpoints keep full validation.
 *
 * The TrustManager accepts ANY certificate chain only for endpoints registered
 * in [SelfSignedTrustRegistry]; every other host is validated against the
 * platform trust store (delegated). Hostname verification is skipped for
 * trusted endpoints (self-signed certs frequently lack matching hostnames) but
 * enforced elsewhere.
 */
class SelfSignedTrustManager(private val registry: SelfSignedTrustRegistry) {

    /** Platform trust store used for non-trusted hosts. */
    private val platformTrustManager: X509ExtendedTrustManager = run {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()
    }

    /** The X509TrustManager handed to OkHttp's sslSocketFactory. */
    val trustManager: X509TrustManager = object : X509ExtendedTrustManager() {

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
            // Client-cert auth is not used by MCP servers; delegate to platform.
            platformTrustManager.checkClientTrusted(chain, authType)
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {
            platformTrustManager.checkClientTrusted(chain, authType, socket)
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {
            platformTrustManager.checkClientTrusted(chain, authType, engine)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {
            if (socket is SSLSocket) {
                val host = socket.handshakeSession.peerHost
                val port = socket.handshakeSession.peerPort
                if (host != null && registry.isTrusted(host, port)) return
            }
            platformTrustManager.checkServerTrusted(chain, authType, socket)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {
            if (engine != null) {
                val host = engine.session.peerHost
                val port = engine.session.peerPort
                if (host != null && registry.isTrusted(host, port)) return
            }
            platformTrustManager.checkServerTrusted(chain, authType, engine)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
            // No host context available — fall through to platform validation.
            platformTrustManager.checkServerTrusted(chain, authType)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            platformTrustManager.acceptedIssuers
    }

    /**
     * SSLSocketFactory on a fresh SSLContext so the platform default is
     * untouched. Hostname verification is left at the platform default:
     * self-signed certs need matching SANs, which is the same constraint the
     * iOS implementation documents for its trust flow.
     */
    val socketFactory: SSLSocketFactory = run {
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        sslContext.socketFactory
    }
}