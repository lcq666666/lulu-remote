// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierStatusParserTest {

    @Test
    fun convertsUint32AndComputesSubnetBaseAccurately() {
        // 10.126.126.5 = (10<<24) | (126<<16) | (126<<8) | 5 = 176061957
        assertEquals("10.126.126.5", EasyTierStatusParser.uint32ToIpv4(176061957L))
        assertEquals("", EasyTierStatusParser.uint32ToIpv4(0L))
        assertEquals("10.126.126.0", EasyTierStatusParser.subnetBaseIpv4("10.126.126.5", 24))
        assertEquals("10.126.0.0", EasyTierStatusParser.subnetBaseIpv4("10.126.126.5", 16))
    }

    @Test
    fun parsesNetworkInstanceRunningInfoMapWithDirectAndRelayedPeers() {
        // 10.126.126.2 = 176061954; 10.126.126.1 = 176061953; 10.126.126.9 = 176061961
        val sample = """
            {
              "map": {
                "lulu_easytier": {
                  "running": true,
                  "error_msg": null,
                  "my_node_info": {
                    "hostname": "xiaomi-14",
                    "virtual_ipv4": {
                      "address": { "addr": 176061954 },
                      "network_length": 24
                    }
                  },
                  "peer_route_pairs": [
                    {
                      "route": {
                        "peer_id": 1001,
                        "hostname": "chiqiangli-pc",
                        "ipv4_addr": { "address": { "addr": 176061953 }, "network_length": 24 },
                        "cost": 1,
                        "path_latency": 22
                      },
                      "peer": {
                        "peer_id": 1001,
                        "conns": [
                          {
                            "is_closed": false,
                            "tunnel": { "tunnel_type": "udp" },
                            "stats": { "latency_us": 18400 }
                          }
                        ]
                      }
                    },
                    {
                      "route": {
                        "peer_id": 1002,
                        "hostname": "lab-gpu",
                        "ipv4_addr": { "address": { "addr": 176061961 }, "network_length": 24 },
                        "cost": 2,
                        "path_latency": 48
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val snap = EasyTierStatusParser.parseNetworkInfosJson(
            rawJson = sample,
            vpnActive = true,
            networkName = "qiangge-home",
        )
        assertTrue(snap.available)
        assertTrue(snap.running)
        assertTrue(snap.vpnActive)
        assertEquals("10.126.126.2", snap.selfIp)
        assertEquals(24, snap.prefixLen)
        assertEquals("xiaomi-14", snap.selfHostname)
        assertEquals("qiangge-home", snap.networkName)
        assertNull(snap.error)
        assertEquals(2, snap.peers.size)

        // Direct P2P peer sorted first
        val first = snap.peers[0]
        assertEquals("chiqiangli-pc", first.hostname)
        assertEquals("10.126.126.1", first.ip)
        assertTrue(first.direct)
        assertEquals(18, first.latencyMs)
        assertEquals("udp", first.tunnelProto)

        val second = snap.peers[1]
        assertEquals("lab-gpu", second.hostname)
        assertEquals("10.126.126.9", second.ip)
        assertFalse(second.direct)
        assertEquals(48, second.latencyMs)
    }

    @Test
    fun snapshotJsonRoundTripsCleanly() {
        val original = EasyTierStatusParser.Snapshot(
            available = true,
            running = true,
            vpnActive = true,
            selfIp = "10.126.126.3",
            prefixLen = 24,
            selfHostname = "phone",
            networkName = "room-a",
            peers = listOf(
                EasyTierStatusParser.PeerEntry(
                    hostname = "home-pc",
                    ip = "10.126.126.1",
                    direct = true,
                    cost = 1,
                    latencyMs = 15,
                    tunnelProto = "udp",
                ),
            ),
            error = null,
        )
        val decoded = EasyTierStatusParser.Snapshot.fromJsonString(original.toJsonString())
        assertEquals(original, decoded)
    }
}
