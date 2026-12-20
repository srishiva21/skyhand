package io.opensky.android.providers

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.URI

/**
 * Exact port of opensky-main/app/gateway-url.js + OkHttp defense-in-depth interceptor.
 * - Rejects credentials in URL, query strings, fragments, whitespace, and repeated /chat/completions.
 * - Enforces HTTPS for all remote/LAN hosts (matching Android's strict network_security_config.xml);
 *   allows cleartext HTTP ONLY on loopback (localhost / 127.0.0.1 / [::1]) for Termux & adb reverse.
 * - Detects Azure OpenAI roots to route to /openai/v1/chat/completions.
 */
object GatewayUrlValidator {
    private val IPV4_REGEX = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$")
    private val PRIVATE_IPV6_REGEX = Regex("^\\[(?:f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):", RegexOption.IGNORE_CASE)
    private val LOCAL_MDNS_REGEX = Regex("^[a-z0-9-]+\\.local$", RegexOption.IGNORE_CASE)
    private val AZURE_REGEX = Regex("^https://[a-z0-9-]+\\.openai\\.azure\\.com$", RegexOption.IGNORE_CASE)
    private val SCHEME_REGEX = Regex("^https?://[^/]", RegexOption.IGNORE_CASE)

    fun isLoopback(host: String): Boolean {
        val h = host.lowercase()
        return h == "localhost" || h == "127.0.0.1" || h == "[::1]" || h == "::1"
    }

    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase()
        val ip = IPV4_REGEX.matchEntire(h)
        if (ip != null) {
            val octets = (1..4).map { ip.groupValues[it].toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b) = octets[0] to octets[1]
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }
        return PRIVATE_IPV6_REGEX.containsMatchIn(h) || LOCAL_MDNS_REGEX.matches(h)
    }

    fun looksLikeApiKey(value: String): Boolean {
        val trimmed = ProviderCatalog.sanitizeKeyInput(value)
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        return when (ProviderCatalog.recognizeApiKey(trimmed)) {
            is KeyRecognition.Matched, is KeyRecognition.Ambiguous -> true
            else -> false
        }
    }

    fun normalizeBaseUrl(value: String?): String {
        val input = value?.trim().orEmpty()
        if (looksLikeApiKey(input)) {
            throw IllegalArgumentException(
                "That looks like an API key, not a server address. Tap 'Use my cloud API key' and paste it there."
            )
        }
        if (input.isEmpty() || !SCHEME_REGEX.containsMatchIn(input) || Regex("[\\s\\\\?#]").containsMatchIn(input)) {
            throw IllegalArgumentException(
                "Enter a server address starting with https:// or http://127.0.0.1 (for example: http://127.0.0.1:11434/v1). Remove spaces, ? or #."
            )
        }
        val uri = try {
            URI(input)
        } catch (_: Exception) {
            throw IllegalArgumentException(
                "Enter a valid server address like https://your-server/v1 or http://127.0.0.1:11434/v1."
            )
        }
        val scheme = uri.scheme?.lowercase() ?: ""
        val host = uri.host ?: ""
        if (scheme !in setOf("http", "https") || host.isEmpty() || !uri.userInfo.isNullOrEmpty()) {
            throw IllegalArgumentException(
                "Enter a server address like https://your-server/v1 without username:password@ inside the URL."
            )
        }
        if (scheme == "http" && !isLoopback(host)) {
            throw IllegalArgumentException(
                "Android blocks unencrypted http:// outside this device. Use https:// (e.g. Tailscale/Caddy) or http://127.0.0.1:<port>/v1 (local / adb reverse)."
            )
        }

        val rawPath = (uri.rawPath ?: "")
            .replace(Regex("/+$"), "")
            .replace(Regex("/+chat/completions$"), "")
        if (rawPath.endsWith("/chat/completions")) {
            throw IllegalArgumentException("Enter the base URL without repeated /chat/completions paths.")
        }

        val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
        val portPart = if (uri.port != -1 && !defaultPort) ":${uri.port}" else ""
        return "$scheme://${host.lowercase()}$portPart$rawPath"
    }

    fun chatCompletionsPath(root: String): String {
        return if (AZURE_REGEX.matches(root)) "/openai/v1/chat/completions" else "/chat/completions"
    }

    fun isOpenLanHttp(root: String): Boolean {
        val uri = try { URI(root) } catch (_: Exception) { return false }
        val host = uri.host ?: return false
        return uri.scheme.equals("http", ignoreCase = true) && !isLoopback(host)
    }

    /**
     * OkHttp interceptor that blocks any cleartext HTTP request to non-loopback hosts
     * at the transport layer (100% aligned with network_security_config.xml).
     */
    class HttpsEnforcingInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            if (!req.isHttps) {
                val host = req.url.host
                if (!isLoopback(host)) {
                    throw IOException("Blocked unencrypted HTTP request to non-loopback host: $host")
                }
            }
            return chain.proceed(req)
        }
    }
}
