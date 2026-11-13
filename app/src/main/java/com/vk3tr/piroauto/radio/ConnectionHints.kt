package com.vk3tr.piroauto.radio

/**
 * A plain-language hint for a failed connection, or null. Added to the log
 * so the tester can fix common set-up problems without help.
 */
object ConnectionHints {
    fun forFailure(reason: String, url: String): String? = when {
        // PiRO with a certificate configured serves only TLS and drops a plain connection.
        url.startsWith("ws://", ignoreCase = true) && reason.contains("unexpected end of stream", ignoreCase = true) ->
            "PiRO may be using HTTPS: try ${url.replaceFirst(Regex("^ws://", RegexOption.IGNORE_CASE), "wss://")}"
        reason.contains("Trust anchor for certification path not found", ignoreCase = true) ->
            "PiRO's certificate isn't trusted by the phone: install its CA certificate in Android's settings, " +
                "or give PiRO a Tailscale certificate (see docs/testing.md)"
        reason.contains("Hostname", ignoreCase = true) && reason.contains("not verified", ignoreCase = true) ->
            "PiRO's certificate is for a different name than the one in the address"
        reason.contains("Expected HTTP 101 response but was '403", ignoreCase = true) ->
            "PiRO refused the connection (its origin check or a proxy in front of it)"
        else -> null
    }
}
