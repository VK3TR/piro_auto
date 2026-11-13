package com.vk3tr.piroauto.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionHintsTest {
    @Test
    fun `plain connection dropped suggests wss`() {
        val hint = ConnectionHints.forFailure(
            "unexpected end of stream on http://piro.example.ts.net:8080/...",
            "ws://piro.example.ts.net:8080/",
        )
        assertEquals("PiRO may be using HTTPS: try wss://piro.example.ts.net:8080/", hint)
    }

    @Test
    fun `untrusted certificate explains the fixes`() {
        val hint = ConnectionHints.forFailure(
            "java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.",
            "wss://piro.example.ts.net:8080/",
        )
        assertTrue(hint!!.startsWith("PiRO's certificate isn't trusted"))
    }

    @Test
    fun `other failures have no hint`() {
        assertNull(ConnectionHints.forFailure("timeout", "wss://piro:8080/"))
        assertNull(ConnectionHints.forFailure("unexpected end of stream", "wss://piro:8080/"))
    }
}
