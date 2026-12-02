// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JVM-testable parser for EasyTier v2.6.4 `collectNetworkInfos()` JSON
 * (`NetworkInstanceRunningInfoMap`).
 */
object EasyTierStatusParser {

    data class PeerEntry(
        val hostname: String,
        val ip: String,
        val direct: Boolean,
        val cost: Int,
        val latencyMs: Int,
        val tunnelProto: String = "",
    )

    data class Snapshot(
        val available: Boolean,
        val running: Boolean = false,
        val vpnActive: Boolean = false,
        val selfIp: String = "",
        val prefixLen: Int = 24,
        val selfHostname: String = "",
        val networkName: String = "",
        val relayInfo: String = "",
        val peers: List<PeerEntry> = emptyList(),
        val error: String? = null,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "available" to available,
            "running" to running,
            "vpnActive" to vpnActive,
            "selfIp" to selfIp,
            "prefixLen" to prefixLen,
            "selfHostname" to selfHostname,
            "networkName" to networkName,
            "relayInfo" to relayInfo,
            "peers" to peers.map { p ->
                mapOf(
                    "hostname" to p.hostname,
                    "ip" to p.ip,
                    "direct" to p.direct,
                    "cost" to p.cost,
                    "latencyMs" to p.latencyMs,
                    "tunnelProto" to p.tunnelProto,
                )
            },
            "error" to error,
        )

        fun toJsonString(): String = JSONObject().apply {
            put("available", available)
            put("running", running)
            put("vpnActive", vpnActive)
            put("selfIp", selfIp)
            put("prefixLen", prefixLen)
            put("selfHostname", selfHostname)
            put("networkName", networkName)
            put("relayInfo", relayInfo)
            put("error", error ?: JSONObject.NULL)
            val arr = JSONArray()
            for (p in peers) {
                arr.put(
                    JSONObject().apply {
                        put("hostname", p.hostname)
                        put("ip", p.ip)
                        put("direct", p.direct)
                        put("cost", p.cost)
                        put("latencyMs", p.latencyMs)
                        put("tunnelProto", p.tunnelProto)
                    },
                )
            }
            put("peers", arr)
        }.toString()

        companion object {
            fun fromJsonString(raw: String): Snapshot {
                val obj = JSONObject(raw)
                val peers = mutableListOf<PeerEntry>()
                val arr = obj.optJSONArray("peers")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONObject(i) ?: continue
                        val ip = p.optString("ip", "").trim()
                        if (ip.isEmpty()) continue
                        peers.add(
                            PeerEntry(
                                hostname = p.optString("hostname", ip),
                                ip = ip,
                                direct = p.optBoolean("direct", false),
                                cost = p.optInt("cost", 2),
                                latencyMs = p.optInt("latencyMs", -1),
                                tunnelProto = p.optString("tunnelProto", ""),
                            ),
                        )
                    }
                }
                val err = if (obj.isNull("error")) null else obj.optString("error", "").ifBlank { null }
                return Snapshot(
                    available = obj.optBoolean("available", false),
                    running = obj.optBoolean("running", false),
                    vpnActive = obj.optBoolean("vpnActive", false),
                    selfIp = obj.optString("selfIp", ""),
                    prefixLen = obj.optInt("prefixLen", 24),
                    selfHostname = obj.optString("selfHostname", ""),
                    networkName = obj.optString("networkName", ""),
                    relayInfo = obj.optString("relayInfo", ""),
                    peers = peers,
                    error = err,
                )
            }
        }
    }

    /** Converts EasyTier protobuf `Ipv4Addr.addr` (uint32 big-endian) to dotted IPv4. */
    fun uint32ToIpv4(raw: Long): String {
        val v = raw and 0xFFFFFFFFL
        if (v == 0L) return ""
        val a = (v ushr 24) and 0xFF
        val b = (v ushr 16) and 0xFF
        val c = (v ushr 8) and 0xFF
        val d = v and 0xFF
        return "$a.$b.$c.$d"
    }

    /** Computes network base address for Android `VpnService.Builder.addRoute(base, prefixLen)`. */
    fun subnetBaseIpv4(ip: String, prefixLen: Int): String {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return ""
        val a = parts[0].toLongOrNull() ?: return ""
        val b = parts[1].toLongOrNull() ?: return ""
        val c = parts[2].toLongOrNull() ?: return ""
        val d = parts[3].toLongOrNull() ?: return ""
        val packed = ((a and 0xFF) shl 24) or ((b and 0xFF) shl 16) or ((c and 0xFF) shl 8) or (d and 0xFF)
        val clamped = prefixLen.coerceIn(0, 32)
        val mask = if (clamped == 0) 0L else (0xFFFFFFFFL shl (32 - clamped)) and 0xFFFFFFFFL
        return uint32ToIpv4(packed and mask)
    }

    fun parseNetworkInfosJson(
        rawJson: String?,
        instanceName: String = EasyTierConfigBuilder.DEFAULT_INSTANCE_NAME,
        vpnActive: Boolean = false,
        networkName: String = "",
    ): Snapshot {
        if (rawJson.isNullOrBlank()) {
            return Snapshot(available = true, running = false, vpnActive = vpnActive, networkName = networkName)
        }
        return try {
            val root = JSONObject(rawJson)
            val mapObj = root.optJSONObject("map") ?: root
            val info = mapObj.optJSONObject(instanceName)
                ?: firstObjectValue(mapObj)
                ?: return Snapshot(available = true, running = false, vpnActive = vpnActive, networkName = networkName)

            val running = info.optBoolean("running", false)
            val errorMsg = if (info.isNull("error_msg")) null else info.optString("error_msg", "").ifBlank { null }

            val myNode = info.optJSONObject("my_node_info")
            val selfHostname = myNode?.optString("hostname", "").orEmpty().trim()
            val (selfIp, prefixLen) = parseIpv4Inet(myNode?.optJSONObject("virtual_ipv4"))

            // Build peer_id -> best direct connection latency & proto map from `peers` or `peer_route_pairs`
            val connLatencyMs = HashMap<Long, Int>()
            val connProto = HashMap<Long, String>()
            fun ingestPeerInfo(peerObj: JSONObject?) {
                if (peerObj == null) return
                val pid = peerObj.optLong("peer_id", -1L)
                if (pid < 0) return
                val conns = peerObj.optJSONArray("conns") ?: return
                var bestMs = Int.MAX_VALUE
                var bestProto = ""
                for (i in 0 until conns.length()) {
                    val conn = conns.optJSONObject(i) ?: continue
                    if (conn.optBoolean("is_closed", false)) continue
                    val stats = conn.optJSONObject("stats")
                    val latUs = stats?.optLong("latency_us", 0L) ?: 0L
                    val ms = if (latUs > 0L) ((latUs + 500L) / 1000L).toInt().coerceAtLeast(1) else Int.MAX_VALUE
                    val proto = conn.optJSONObject("tunnel")?.optString("tunnel_type", "").orEmpty()
                    if (ms < bestMs || bestProto.isEmpty()) {
                        bestMs = ms
                        bestProto = proto
                    }
                }
                if (bestMs < Int.MAX_VALUE) connLatencyMs[pid] = bestMs
                if (bestProto.isNotEmpty()) connProto[pid] = bestProto
            }

            val peersArr = info.optJSONArray("peers")
            if (peersArr != null) {
                for (i in 0 until peersArr.length()) {
                    ingestPeerInfo(peersArr.optJSONObject(i))
                }
            }

            val parsedPeers = LinkedHashMap<String, PeerEntry>()
            var relayInfo = ""
            fun ingestRoute(routeObj: JSONObject?) {
                if (routeObj == null) return
                val (ip, _) = parseIpv4Inet(routeObj.optJSONObject("ipv4_addr"))
                val hostname = routeObj.optString("hostname", "").trim()
                val peerId = routeObj.optLong("peer_id", -1L)
                val cost = routeObj.optInt("cost", 2)
                val pathLat = routeObj.optInt("path_latency", -1)
                val latMs = connLatencyMs[peerId] ?: if (pathLat > 0) pathLat else -1
                val proto = connProto[peerId] ?: ""
                if (ip.isEmpty()) {
                    // Foreign/public bootstrap relay peer has no room IPv4; surface it as status!
                    if (relayInfo.isEmpty() && (hostname.isNotEmpty() || latMs > 0)) {
                        val name = hostname.ifEmpty { "引导节点" }
                        relayInfo = if (latMs > 0) "$name · ${latMs}ms" else name
                    }
                    return
                }
                if (ip == selfIp) return
                parsedPeers[ip] = PeerEntry(
                    hostname = hostname.ifEmpty { ip },
                    ip = ip,
                    direct = cost == 1,
                    cost = cost,
                    latencyMs = latMs,
                    tunnelProto = proto,
                )
            }

            val pairsArr = info.optJSONArray("peer_route_pairs")
            if (pairsArr != null && pairsArr.length() > 0) {
                for (i in 0 until pairsArr.length()) {
                    val pair = pairsArr.optJSONObject(i) ?: continue
                    ingestPeerInfo(pair.optJSONObject("peer"))
                    ingestRoute(pair.optJSONObject("route"))
                }
            } else {
                val routesArr = info.optJSONArray("routes")
                if (routesArr != null) {
                    for (i in 0 until routesArr.length()) {
                        ingestRoute(routesArr.optJSONObject(i))
                    }
                }
            }

            Snapshot(
                available = true,
                running = running,
                vpnActive = vpnActive,
                selfIp = selfIp,
                prefixLen = prefixLen,
                selfHostname = selfHostname,
                networkName = networkName,
                relayInfo = relayInfo,
                peers = parsedPeers.values.sortedWith(
                    compareByDescending<PeerEntry> { it.direct }
                        .thenBy { if (it.latencyMs < 0) Int.MAX_VALUE else it.latencyMs }
                        .thenBy { it.hostname.lowercase() },
                ),
                error = errorMsg,
            )
        } catch (t: Throwable) {
            Snapshot(
                available = true,
                running = false,
                vpnActive = vpnActive,
                networkName = networkName,
                error = "解析 EasyTier 状态失败：${t.message}",
            )
        }
    }

    private fun parseIpv4Inet(obj: JSONObject?): Pair<String, Int> {
        if (obj == null) return "" to 24
        val prefix = obj.optInt("network_length", 24).coerceIn(8, 32)
        val addrObj = obj.optJSONObject("address")
        if (addrObj != null) {
            val num = addrObj.optLong("addr", 0L)
            if (num != 0L) return uint32ToIpv4(num) to prefix
        }
        val strAddr = obj.optString("address", "").trim()
        if (strAddr.contains('.')) return strAddr to prefix
        return "" to prefix
    }

    private fun firstObjectValue(obj: JSONObject): JSONObject? {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val candidate = obj.optJSONObject(keys.next())
            if (candidate != null) return candidate
        }
        return null
    }
}
