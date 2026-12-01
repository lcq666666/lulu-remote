// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Kotlin JSON parser and IPC serializer for Tailscale LocalAPI
 * `/localapi/v0/status`, `/localapi/v0/prefs`, `ipn.Notify`, and cross-process
 * (`:mesh` <-> main UI) snapshot transport.
 *
 * Kept free of Android framework and `libtailscale` dependencies so it runs
 * safely in both processes and is directly unit-tested on JVM.
 */
object LuluMeshStatusParser {

    data class PeerInfo(
        val hostname: String,
        val dnsName: String,
        val ip: String,
        val online: Boolean,
        val os: String,
    ) {
        fun toFlutterMap(): Map<String, Any?> = mapOf(
            "hostname" to hostname,
            "dnsName" to dnsName,
            "ip" to ip,
            "online" to online,
            "os" to os,
        )

        fun toJsonObject(): JSONObject = JSONObject().apply {
            put("hostname", hostname)
            put("dnsName", dnsName)
            put("ip", ip)
            put("online", online)
            put("os", os)
        }
    }

    data class MeshSnapshot(
        val available: Boolean = true,
        val backendState: String = "Stopped",
        val vpnActive: Boolean = false,
        val selfIp: String = "",
        val selfHostname: String = "",
        val tailnetName: String = "",
        val authUrl: String = "",
        val controlUrl: String = "",
        val peers: List<PeerInfo> = emptyList(),
        val error: String? = null,
    ) {
        fun toFlutterMap(): Map<String, Any?> = mapOf(
            "available" to available,
            "backendState" to backendState,
            "vpnActive" to vpnActive,
            "selfIp" to selfIp,
            "selfHostname" to selfHostname,
            "tailnetName" to tailnetName,
            "authUrl" to authUrl,
            "controlUrl" to controlUrl,
            "peers" to peers.map { it.toFlutterMap() },
            "error" to error,
        )

        fun toJsonString(): String = JSONObject().apply {
            put("available", available)
            put("backendState", backendState)
            put("vpnActive", vpnActive)
            put("selfIp", selfIp)
            put("selfHostname", selfHostname)
            put("tailnetName", tailnetName)
            put("authUrl", authUrl)
            put("controlUrl", controlUrl)
            put("peers", JSONArray().apply { peers.forEach { put(it.toJsonObject()) } })
            if (error != null) put("error", error)
        }.toString()
    }

    fun fromSnapshotJson(rawJson: String): MeshSnapshot {
        val obj = try {
            JSONObject(rawJson)
        } catch (_: Throwable) {
            return MeshSnapshot(available = true, backendState = "Stopped", error = "无法解析组网状态。")
        }
        val peers = mutableListOf<PeerInfo>()
        val arr = obj.optJSONArray("peers")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                peers.add(
                    PeerInfo(
                        hostname = p.optString("hostname", ""),
                        dnsName = p.optString("dnsName", ""),
                        ip = p.optString("ip", ""),
                        online = p.optBoolean("online", false),
                        os = p.optString("os", ""),
                    ),
                )
            }
        }
        val err = obj.optString("error", "").trim().ifEmpty { null }
        return MeshSnapshot(
            available = obj.optBoolean("available", false),
            backendState = obj.optString("backendState", "Stopped"),
            vpnActive = obj.optBoolean("vpnActive", false),
            selfIp = obj.optString("selfIp", ""),
            selfHostname = obj.optString("selfHostname", ""),
            tailnetName = obj.optString("tailnetName", ""),
            authUrl = obj.optString("authUrl", ""),
            controlUrl = obj.optString("controlUrl", ""),
            peers = peers,
            error = err,
        )
    }

    /** Prefers an IPv4 address (e.g. `100.64.x.x`), falling back to the first non-empty IP. */
    fun pickPreferredIp(ips: JSONArray?): String {
        if (ips == null || ips.length() == 0) return ""
        var fallback = ""
        for (i in 0 until ips.length()) {
            val candidate = ips.optString(i, "").trim()
            if (candidate.isEmpty()) continue
            if (fallback.isEmpty()) fallback = candidate
            if (!candidate.contains(':')) return candidate
        }
        return fallback
    }

    fun parseStatusJson(
        rawJson: String,
        vpnActive: Boolean,
        controlUrl: String = "",
        notifyAuthUrl: String = "",
    ): MeshSnapshot {
        val root = try {
            JSONObject(rawJson)
        } catch (_: Throwable) {
            return MeshSnapshot(
                available = true,
                backendState = "Stopped",
                vpnActive = vpnActive,
                controlUrl = controlUrl,
                authUrl = notifyAuthUrl,
            )
        }

        val backendState = root.optString("BackendState", "Stopped").trim().ifEmpty { "Stopped" }
        val statusAuthUrl = root.optString("AuthURL", "").trim()
        val effectiveAuthUrl = statusAuthUrl.ifEmpty {
            if (backendState == "NeedsLogin" || backendState == "NeedsMachineAuth") {
                notifyAuthUrl.trim()
            } else {
                ""
            }
        }

        val selfObj = root.optJSONObject("Self")
        val selfIp = pickPreferredIp(selfObj?.optJSONArray("TailscaleIPs"))
        val selfHostname = selfObj?.optString("HostName", "")?.trim() ?: ""

        val tailnetObj = root.optJSONObject("CurrentTailnet")
        val tailnetName = tailnetObj?.optString("Name", "")?.trim()
            ?: root.optString("MagicDNSSuffix", "").trim()

        val peers = mutableListOf<PeerInfo>()
        val peerMap = root.optJSONObject("Peer")
        if (peerMap != null) {
            val keys = peerMap.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val peerObj = peerMap.optJSONObject(key) ?: continue
                val ip = pickPreferredIp(peerObj.optJSONArray("TailscaleIPs"))
                if (ip.isEmpty()) continue
                peers.add(
                    PeerInfo(
                        hostname = peerObj.optString("HostName", "").trim(),
                        dnsName = peerObj.optString("DNSName", "").trim(),
                        ip = ip,
                        online = peerObj.optBoolean("Online", false),
                        os = peerObj.optString("OS", "").trim(),
                    ),
                )
            }
        }

        return MeshSnapshot(
            available = true,
            backendState = backendState,
            vpnActive = vpnActive,
            selfIp = selfIp,
            selfHostname = selfHostname,
            tailnetName = tailnetName,
            authUrl = effectiveAuthUrl,
            controlUrl = controlUrl,
            peers = peers,
        )
    }

    /** Extracts a `BrowseToURL` from an `ipn.Notify` JSON event if present. */
    fun extractBrowseToUrl(notifyJson: String): String? {
        return try {
            val root = JSONObject(notifyJson)
            val url = root.optString("BrowseToURL", "").trim()
            url.ifEmpty { null }
        } catch (_: Throwable) {
            null
        }
    }

    /** Builds a Tailscale LocalAPI `PATCH /localapi/v0/prefs` JSON payload. */
    fun buildMaskedPrefsJson(
        wantRunning: Boolean? = null,
        controlUrl: String? = null,
        hostname: String? = null,
    ): String {
        val obj = JSONObject()
        if (wantRunning != null) {
            obj.put("WantRunning", wantRunning)
            obj.put("WantRunningSet", true)
        }
        if (controlUrl != null) {
            obj.put("ControlURL", controlUrl.trim())
            obj.put("ControlURLSet", true)
        }
        if (hostname != null && hostname.trim().isNotEmpty()) {
            obj.put("Hostname", hostname.trim())
            obj.put("HostnameSet", true)
        }
        return obj.toString()
    }

    /** Builds a Tailscale LocalAPI `POST /localapi/v0/start` JSON payload with AuthKey. */
    fun buildStartOptionsJson(
        authKey: String,
        controlUrl: String?,
        hostname: String?,
    ): String {
        val prefs = JSONObject().apply {
            put("WantRunning", true)
            put("WantRunningSet", true)
            if (controlUrl != null) {
                put("ControlURL", controlUrl.trim())
                put("ControlURLSet", true)
            }
            if (hostname != null && hostname.trim().isNotEmpty()) {
                put("Hostname", hostname.trim())
                put("HostnameSet", true)
            }
        }
        return JSONObject().apply {
            put("AuthKey", authKey.trim())
            put("UpdatePrefs", prefs)
        }.toString()
    }
}
