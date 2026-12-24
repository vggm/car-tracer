package dev.lnk.cartrace.panel

import java.net.URI
import java.net.URLDecoder

/** Pure URL decisions for the WebView, kept free of Android types so they are unit-testable. */
object PanelLinks {
    const val RETRY_URL = "cartrace://retry"

    fun isRetry(url: String): Boolean = url == RETRY_URL

    /** The text of "cartrace://share?text=…", decoded; null for any other URL or an empty text. */
    fun shareText(url: String): String? = try {
        val uri = URI(url)
        if (uri.scheme != "cartrace" || uri.rawAuthority != "share" || !uri.rawPath.isNullOrEmpty()) {
            null
        } else {
            uri.rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("text=") }
                ?.removePrefix("text=")
                // URLDecoder is for forms, where "+" is a space; here it is a plain "+".
                ?.let { URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8) }
                ?.takeIf { it.isNotEmpty() }
        }
    } catch (e: java.net.URISyntaxException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** True when [url] has the same scheme, host and port as [panelUrl]. */
    fun isInternal(url: String, panelUrl: String): Boolean {
        val target = origin(url) ?: return false
        val panel = origin(panelUrl) ?: return false
        return target == panel
    }

    /** "scheme://host:port" of [url], or null when it has no such origin. */
    fun originOf(url: String): String? = origin(url)?.let { (scheme, host, port) -> "$scheme://$host:$port" }

    private fun origin(url: String): Triple<String, String, Int>? = try {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        if (scheme == null || host == null) {
            null
        } else {
            val port = if (uri.port != -1) uri.port else when (scheme) {
                "http" -> 80
                "https" -> 443
                else -> -1
            }
            Triple(scheme, host, port)
        }
    } catch (e: java.net.URISyntaxException) {
        null
    }
}
