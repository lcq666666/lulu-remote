// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuluMeshStatusParserTest {

    @Test
    fun parsesRunningStatusWithIpv4PreferenceAndPeers() {
        val sample = """
            {
              "BackendState": "Running",
              "AuthURL": "",
              "CurrentTailnet": { "Name": "lab.ts.net" },
              "Self": {
                "HostName": "pixel-8",
                "TailscaleIPs": ["fd7a:115c:a1e0::1", "100.64.10.2"]
              },
              "Peer": {
                "nodekey:1": {
                  "HostName": "lab-rtx4090",
                  "DNSName": "lab-rtx4090.lab.ts.net.",
                  "TailscaleIPs": ["fd7a:115c:a1e0::9", "100.64.10.9"],
                  "Online": true,
                  "OS": "windows"
                },
                "nodekey:2": {
                  "HostName": "macbook",
                  "DNSName": "macbook.lab.ts.net.",
                  "TailscaleIPs": ["100.64.10.22"],
                  "Online": false,
                  "OS": "macOS"
                }
              }
            }
        """.trimIndent()

        val snap = LuluMeshStatusParser.parseStatusJson(sample, vpnActive = true)
        assertTrue(snap.available)
        assertEquals("Running", snap.backendState)
        assertTrue(snap.vpnActive)
        assertEquals("100.64.10.2", snap.selfIp)
        assertEquals("pixel-8", snap.selfHostname)
        assertEquals("lab.ts.net", snap.tailnetName)
        assertEquals("", snap.authUrl)
        assertEquals(2, snap.peers.size)

        val winPeer = snap.peers.first { it.hostname == "lab-rtx4090" }
        assertEquals("100.64.10.9", winPeer.ip)
        assertTrue(winPeer.online)
        assertEquals("windows", winPeer.os)
    }

    @Test
    fun usesNotifyAuthUrlWhenNeedsLoginAndStatusAuthUrlIsEmpty() {
        val sample = """{"BackendState":"NeedsLogin","AuthURL":""}"""
        val snap = LuluMeshStatusParser.parseStatusJson(
            rawJson = sample,
            vpnActive = true,
            controlUrl = "https://hs.example.com",
            notifyAuthUrl = "https://hs.example.com/register/abc123",
        )
        assertEquals("NeedsLogin", snap.backendState)
        assertEquals("https://hs.example.com/register/abc123", snap.authUrl)
        assertEquals("https://hs.example.com", snap.controlUrl)
    }

    @Test
    fun extractsBrowseToUrlFromNotifyPayload() {
        assertEquals(
            "https://login.tailscale.com/a/123456",
            LuluMeshStatusParser.extractBrowseToUrl(
                """{"State":3,"BrowseToURL":"https://login.tailscale.com/a/123456"}""",
            ),
        )
        assertNull(LuluMeshStatusParser.extractBrowseToUrl("""{"State":5}"""))
        assertNull(LuluMeshStatusParser.extractBrowseToUrl("invalid-json"))
    }

    @Test
    fun buildsMaskedPrefsAndStartOptionsJsonCleanly() {
        val prefs = LuluMeshStatusParser.buildMaskedPrefsJson(
            wantRunning = true,
            controlUrl = "https://headscale.lab.edu",
            hostname = "my-phone",
        )
        assertTrue(prefs.contains("\"WantRunning\":true"))
        assertTrue(prefs.contains("\"WantRunningSet\":true"))
        assertTrue(prefs.contains("\"ControlURL\":\"https://headscale.lab.edu\""))
        assertTrue(prefs.contains("\"ControlURLSet\":true"))
        assertTrue(prefs.contains("\"Hostname\":\"my-phone\""))

        val start = LuluMeshStatusParser.buildStartOptionsJson(
            authKey = "tskey-auth-1234567890",
            controlUrl = "https://headscale.lab.edu",
            hostname = null,
        )
        assertTrue(start.contains("\"AuthKey\":\"tskey-auth-1234567890\""))
        assertTrue(start.contains("\"UpdatePrefs\""))
    }

    @Test
    fun cipherFramingRoundTripsAndRejectsCorruptBlobs() {
        val iv = ByteArray(12) { (it + 1).toByte() }
        val ct = "encrypted-tailscale-state".toByteArray(Charsets.UTF_8)
        val encoded = TailscaleStateCipher.encodeFrame(iv, ct)
        val decoded = TailscaleStateCipher.decodeFrame(encoded)
        assertNotNull(decoded)
        assertArrayEquals(iv, decoded!!.first)
        assertArrayEquals(ct, decoded.second)

        assertNull(TailscaleStateCipher.decodeFrame(""))
        assertNull(TailscaleStateCipher.decodeFrame("not-valid-base64!!!"))
    }

    @Test
    fun snapshotIpcJsonRoundTripsCleanly() {
        val original = LuluMeshStatusParser.MeshSnapshot(
            available = true,
            backendState = "Running",
            vpnActive = true,
            selfIp = "100.64.2.5",
            selfHostname = "phone",
            tailnetName = "lab.ts.net",
            authUrl = "",
            controlUrl = "https://hs.lab.edu",
            peers = listOf(
                LuluMeshStatusParser.PeerInfo(
                    hostname = "lab-pc",
                    dnsName = "lab-pc.lab.ts.net.",
                    ip = "100.64.2.10",
                    online = true,
                    os = "windows",
                ),
            ),
            error = null,
        )
        val decoded = LuluMeshStatusParser.fromSnapshotJson(original.toJsonString())
        assertEquals(original, decoded)
    }
}
