package com.ikykalok.notype.network

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

object ProviderUrlValidator {

    data class ValidationResult(
        val isValid: Boolean,
        val normalizedUrl: String,
        val isLocalOrLan: Boolean,
        val errorMessage: String? = null
    )

    fun normalizeAndValidate(rawInput: String): ValidationResult {
        var trimmed = rawInput.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return ValidationResult(false, "", false, "Base URL cannot be empty.")
        }

        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("ws://", ignoreCase = true) &&
            !trimmed.startsWith("wss://", ignoreCase = true)
        ) {
            val hostPart = trimmed.substringBefore('/').substringBefore(':')
            val defaultScheme = if (isLocalOrPrivateHost(hostPart)) "http" else "https"
            trimmed = "$defaultScheme://$trimmed"
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return ValidationResult(false, trimmed, false, "Malformed URL. Example: https://api.groq.com/openai/v1")

        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (scheme !in setOf("http", "https", "ws", "wss") || host.isEmpty()) {
            return ValidationResult(false, trimmed, false, "URL must include a valid scheme and host.")
        }
        if (!uri.userInfo.isNullOrEmpty() || uri.query != null || uri.fragment != null) {
            return ValidationResult(false, trimmed, false, "Remove embedded credentials, query params, or fragments from Base URL.")
        }

        val localOrLan = isLocalOrPrivateHost(host)
        if ((scheme == "http" || scheme == "ws") && !localOrLan) {
            return ValidationResult(
                false,
                trimmed,
                false,
                "Cleartext HTTP/WS is only allowed for localhost or private LAN addresses. Use HTTPS/WSS for public servers."
            )
        }

        val path = (uri.rawPath ?: "").trimEnd('/')
        val portSegment = if (uri.port != -1) ":${uri.port}" else ""
        val normalizedPath = if (path.isEmpty()) "/v1" else path
        val normalized = "$scheme://$host$portSegment$normalizedPath"

        return ValidationResult(true, normalized, localOrLan, null)
    }

    /**
     * Preserves an explicit path if the user entered one (e.g. /openai/v1 or /api/v1),
     * or appends /v1 only when no path was provided at all.
     */
    fun normalizePreservingPath(rawInput: String): ValidationResult {
        var trimmed = rawInput.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return ValidationResult(false, "", false, "Base URL cannot be empty.")
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("ws://", ignoreCase = true) &&
            !trimmed.startsWith("wss://", ignoreCase = true)
        ) {
            val hostPart = trimmed.substringBefore('/').substringBefore(':')
            val defaultScheme = if (isLocalOrPrivateHost(hostPart)) "http" else "https"
            trimmed = "$defaultScheme://$trimmed"
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return ValidationResult(false, trimmed, false, "Malformed URL.")

        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (scheme !in setOf("http", "https", "ws", "wss") || host.isEmpty()) {
            return ValidationResult(false, trimmed, false, "URL must include a valid host.")
        }
        if (!uri.userInfo.isNullOrEmpty() || uri.query != null || uri.fragment != null) {
            return ValidationResult(false, trimmed, false, "Remove credentials, query, or fragment from Base URL.")
        }
        val localOrLan = isLocalOrPrivateHost(host)
        if ((scheme == "http" || scheme == "ws") && !localOrLan) {
            return ValidationResult(
                false,
                trimmed,
                false,
                "Cleartext HTTP/WS is permitted only for localhost/127.0.0.1 and private LAN IPs. Use HTTPS/WSS for public hosts."
            )
        }
        val portSegment = if (uri.port != -1) ":${uri.port}" else ""
        val path = (uri.rawPath ?: "").trimEnd('/')
        val normalized = "$scheme://$host$portSegment$path"
        return ValidationResult(true, normalized, localOrLan, null)
    }

    fun isLocalOrPrivateHost(host: String): Boolean {
        val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2" || h.endsWith(".local")) {
            return true
        }
        val ipv4 = parseIpv4(h) ?: return false
        val b0 = ipv4[0].toInt() and 0xFF
        val b1 = ipv4[1].toInt() and 0xFF
        return when {
            b0 == 127 -> true // Loopback 127.0.0.0/8
            b0 == 10 -> true // Private 10.0.0.0/8
            b0 == 172 && b1 in 16..31 -> true // Private 172.16.0.0/12
            b0 == 192 && b1 == 168 -> true // Private 192.168.0.0/16
            b0 == 169 && b1 == 254 -> true // Link-local 169.254.0.0/16
            b0 == 100 && b1 in 64..127 -> true // CGNAT / Tailscale 100.64.0.0/10
            else -> false
        }
    }

    private fun parseIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            bytes[i] = v.toByte()
        }
        return runCatching {
            val addr = InetAddress.getByAddress(bytes)
            if (addr is Inet4Address) bytes else null
        }.getOrNull()
    }
}
