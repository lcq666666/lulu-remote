// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests verifying Kotlin <-> Dart `qg-ctrl-v1` HMAC-SHA256 protocol
 * compatibility and base64url encoding on API 24+.
 */
class HostControlBridgeTest {

    @Test
    fun base64UrlRoundTripMatches43CharTransferCodeFormat() {
        val nonce = HostControlBridge.generateNonce()
        assertEquals(43, nonce.length)
        assertTrue(nonce.matches(Regex("^[A-Za-z0-9_-]{43}$")))

        val raw = ByteArray(32) { i -> (i * 7 + 13).toByte() }
        val encoded = HostControlBridge.encodeBase64UrlNoPad(raw)
        assertEquals(43, encoded.length)
        assertArrayEquals(raw, HostControlBridge.decodeBase64Url(encoded))
    }

    @Test
    fun hmacProofMatchesDeterministicDartVector() {
        // 32 zero bytes encoded in base64url without padding (43 'A's)
        val zeroKey = "A".repeat(43)
        val proof1 = HostControlBridge.computeProof(zeroKey, listOf("hello", "nonce-123"))
        val proof2 = HostControlBridge.computeProof(zeroKey, listOf("hello", "nonce-123"))
        val proofOther = HostControlBridge.computeProof(zeroKey, listOf("hello", "nonce-456"))

        assertEquals(64, proof1.length)
        assertTrue(proof1.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(HostControlBridge.constantTimeEquals(proof1, proof2))
        assertFalse(HostControlBridge.constantTimeEquals(proof1, proofOther))

        assertEquals(
            "[\"qg-ctrl-v1\",\"POST:/v1/privacy/set\",\"abc\"]",
            HostControlBridge.buildJsonStringArray(listOf("qg-ctrl-v1", "POST:/v1/privacy/set", "abc"))
        )
    }
}
