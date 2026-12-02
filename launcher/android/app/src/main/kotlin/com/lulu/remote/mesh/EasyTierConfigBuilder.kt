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

    val DEFAULT_PUBLIC_PEERS: List<String> = listOf(
        "tcp://public.easytier.cn:11010",
        "udp://public.easytier.cn:11010",
    )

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
        val cleanIpv4 = ipv4Cidr.trim()

        val sb = StringBuilder()
        sb.append("instance_name = ").append(tomlString(instanceName)).append('\n')
        sb.append("hostname = ").append(tomlString(cleanHost)).append('\n')
        if (cleanIpv4.isNotEmpty()) {
            sb.append("ipv4 = ").append(tomlString(cleanIpv4)).append('\n')
            sb.append("dhcp = false\n")
        } else {
            sb.append("dhcp = true\n")
        }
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
