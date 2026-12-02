// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

/**
 * Pure JVM-testable TOML config generator for embedded EasyTier v2.6.4.
 *
 * Defaults prioritize China domestic discovery & direct hole-punching:
 * - Domestic public bootstrap peers (`public.easytier.cn`) which naturally
 *   match Clash `GEOIP,CN,DIRECT` without modifying proxy rules.
 * - IPv6 direct enabled (`disable_ipv6 = false`) for zero-NAT campus/5G links.
 * - Symmetric NAT hole punching enabled (`disable_sym_hole_punching = false`).
 * - Latency-first routing (`latency_first = true`) so direct P2P always beats relay.
 */
object EasyTierConfigBuilder {

    const val DEFAULT_INSTANCE_NAME = "lulu_easytier"
    const val DEFAULT_MTU = 1360
    const val DEFAULT_PREFIX_LEN = 16

    /**
     * Default multi-protocol bootstrap pool:
     * - `wss://ouret.ccwu.cc` uses standard TLS port 443 so strict campus/enterprise
     *   firewalls and Clash TUN pass initial peer discovery reliably, after which
     *   EasyTier upgrades directly to IPv4/IPv6 UDP P2P (`latency_first = true`).
     * - `tcp/udp://public.easytier.top:11010` kept as fallback bootstrap nodes.
     */
    val DEFAULT_PUBLIC_PEERS: List<String> = listOf(
        "wss://ouret.ccwu.cc",
        "tcp://public.easytier.top:11010",
        "udp://public.easytier.top:11010",
    )

    /**
     * Computes a deterministic, collision-resistant virtual IPv4 inside `10.126.0.0/16`
     * (64,000+ slots) so EasyTier activates its virtual NIC immediately (<1s) even when
     * this device is the first node in a room (avoiding EasyTier's `dhcp = true` wait
     * when `routes.is_empty()`).
     */
    fun deterministicIpv4Cidr(seed: String): String {
        val bytes = seed.trim().ifEmpty { "lulu-android" }.toByteArray(Charsets.UTF_8)
        // FNV-1a 32-bit hash for stable, cross-platform deterministic allocation.
        var hash = 0x811c9dc5L
        for (b in bytes) {
            hash = hash xor (b.toLong() and 0xFFL)
            hash = (hash * 0x01000193L) and 0xFFFFFFFFL
        }
        val octet3 = ((hash ushr 8) % 254L).toInt() + 1 // 1..254
        val octet4 = (hash % 252L).toInt() + 2 // 2..253
        return "10.126.$octet3.$octet4/$DEFAULT_PREFIX_LEN"
    }

    fun buildToml(
        networkName: String,
        networkSecret: String,
        hostname: String,
        customPeers: List<String> = emptyList(),
        instanceName: String = DEFAULT_INSTANCE_NAME,
        ipv4Cidr: String = "",
        mtu: Int = DEFAULT_MTU,
    ): String {
        val cleanName = networkName.trim()
        require(cleanName.isNotEmpty()) { "房间名称不能为空" }
        val cleanSecret = networkSecret.trim()
        val cleanHost = sanitizeHostname(hostname)
        val peers = normalizePeers(customPeers).ifEmpty { DEFAULT_PUBLIC_PEERS }
        val resolvedIpv4 = ipv4Cidr.trim().ifEmpty {
            deterministicIpv4Cidr("android:$cleanHost:$cleanName")
        }

        val sb = StringBuilder()
        sb.append("instance_name = ").append(tomlString(instanceName)).append('\n')
        sb.append("hostname = ").append(tomlString(cleanHost)).append('\n')
        sb.append("ipv4 = ").append(tomlString(resolvedIpv4)).append('\n')
        sb.append("dhcp = false\n")
        sb.append("listeners = [\n")
        sb.append("  \"udp://0.0.0.0:11010\",\n")
        sb.append("  \"tcp://0.0.0.0:11010\",\n")
        sb.append("]\n\n")

        sb.append("[network_identity]\n")
        sb.append("network_name = ").append(tomlString(cleanName)).append('\n')
        sb.append("network_secret = ").append(tomlString(cleanSecret)).append("\n\n")

        for (peer in peers) {
            sb.append("[[peer]]\n")
            sb.append("uri = ").append(tomlString(peer)).append("\n\n")
        }

        sb.append("[flags]\n")
        sb.append("latency_first = true\n")
        sb.append("bind_device = false\n")
        sb.append("disable_ipv6 = false\n")
        sb.append("disable_p2p = false\n")
        sb.append("disable_udp_hole_punching = false\n")
        sb.append("disable_sym_hole_punching = false\n")
        sb.append("enable_kcp_proxy = false\n")
        sb.append("enable_quic_proxy = false\n")
        sb.append("multi_thread = true\n")
        sb.append("mtu = ").append(mtu.coerceIn(1200, 1500)).append('\n')
        return sb.toString()
    }

    fun normalizePeers(rawPeers: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in rawPeers) {
            for (part in raw.split(',', '\n', ';')) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val withScheme = if (trimmed.contains("://")) trimmed else "tcp://$trimmed"
                out.add(withScheme)
            }
        }
        return out.toList()
    }

    fun sanitizeHostname(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "-")
            .trim('-')
            .take(40)
        return cleaned.ifEmpty { "lulu-android" }
    }

    fun tomlString(value: String): String {
        val escaped = buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }
        return escaped
    }
}
