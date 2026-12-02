// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierConfigBuilderTest {

    @Test
    fun buildsDefaultBootstrapTomlWithDeterministicIpv4AndP2pFlags() {
        val toml = EasyTierConfigBuilder.buildToml(
            networkName = "qiangge-home",
            networkSecret = "s3cr\"et\\pass",
            hostname = "Xiaomi 14 Pro",
        )
        assertTrue(toml.contains("instance_name = \"lulu_easytier\""))
        assertTrue(toml.contains("hostname = \"Xiaomi-14-Pro\""))
        assertTrue(Regex("""ipv4 = "10\.126\.\d+\.\d+/16"""").containsMatchIn(toml))
        assertTrue(toml.contains("dhcp = false"))
        assertTrue(toml.contains("network_name = \"qiangge-home\""))
        assertTrue(toml.contains("network_secret = \"s3cr\\\"et\\\\pass\""))
        assertTrue(toml.contains("uri = \"wss://ouret.ccwu.cc\""))
        assertTrue(toml.contains("uri = \"tcp://public.easytier.top:11010\""))
        assertTrue(toml.contains("latency_first = true"))
        assertTrue(toml.contains("bind_device = false"))
        assertTrue(toml.contains("disable_ipv6 = false"))
        assertTrue(toml.contains("disable_sym_hole_punching = false"))
        assertTrue(toml.contains("mtu = 1360"))
    }

    @Test
    fun normalizesCustomPeersAndOverridesDefaults() {
        val peers = EasyTierConfigBuilder.normalizePeers(
            listOf("1.2.3.4:11010, udp://5.6.7.8:11010; 1.2.3.4:11010"),
        )
        assertEquals(listOf("tcp://1.2.3.4:11010", "udp://5.6.7.8:11010"), peers)

        val toml = EasyTierConfigBuilder.buildToml(
            networkName = "lab-room",
            networkSecret = "pass1234",
            hostname = "pixel",
            customPeers = peers,
        )
        assertTrue(toml.contains("uri = \"tcp://1.2.3.4:11010\""))
        assertTrue(toml.contains("uri = \"udp://5.6.7.8:11010\""))
        assertFalse(toml.contains("ouret.ccwu.cc"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankNetworkName() {
        EasyTierConfigBuilder.buildToml(
            networkName = "   ",
            networkSecret = "abc",
            hostname = "phone",
        )
    }

    @Test
    fun sanitizesHostnameCleanly() {
        assertEquals("lulu-android", EasyTierConfigBuilder.sanitizeHostname("   !!!   "))
        assertEquals("my_pc.01", EasyTierConfigBuilder.sanitizeHostname("my_pc.01"))
    }
}
