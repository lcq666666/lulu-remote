// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin client speaking LULU's TCP 47995 `qg-ctrl-v1` HMAC-SHA256
 * challenge-response protocol directly from Android `StreamActivity` for
 * instant in-session privacy curtain toggle, bidirectional clipboard sync,
 * adaptive display resolution switching, hardware telemetry, and SAS.
 */
class HostControlBridge(
    private val hostAddress: String,
    private val controlCode: String,
    private val port: Int = 47995
) {
    data class DisplayModeInfo(val width: Int, val height: Int, val refreshHz: Int)
    data class DisplayEntry(
        val deviceName: String,
        val friendlyName: String,
        val primary: Boolean,
        val isVirtual: Boolean,
        val currentWidth: Int,
        val currentHeight: Int,
        val currentHz: Int,
        val modes: List<DisplayModeInfo>
    )
    data class PrivacyStatus(
        val active: Boolean,
        val dismissedByHost: Boolean,
        val mode: String
    )
    data class HardwareInfo(
        val cpuPercent: Int,
        val memoryUsedMb: Long,
        val memoryTotalMb: Long,
        val gpuName: String,
        val uptimeSeconds: Long
    )
    data class MicGrant(
        val port: Int,
        val token: String,
        val virtualCableDetected: Boolean,
        val selectedDevice: String
    )

    companion object {
        private val random = SecureRandom()
        private const val URL_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        /** Generates a 43-char URL-safe base64 nonce matching Dart's `newTransferCode()`. */
        fun generateNonce(): String {
            val bytes = ByteArray(32)
            random.nextBytes(bytes)
            return encodeBase64UrlNoPad(bytes)
        }

        /** Computes the `qg-ctrl-v1` HMAC-SHA256 hex digest matching Dart `HostControlServer`. */
        fun computeProof(keyBase64Url: String, fields: List<String>): String =
            computeProofWithPrefix("qg-ctrl-v1", keyBase64Url, fields)

        fun computeProofWithPrefix(prefix: String, keyBase64Url: String, fields: List<String>): String {
            val keyBytes = decodeBase64Url(keyBase64Url)
            val payload = buildJsonStringArray(listOf(prefix) + fields)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
            val digest = mac.doFinal(payload.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }

        fun constantTimeEquals(a: String?, b: String): Boolean {
            if (a == null || a.length != b.length) return false
            var diff = 0
            for (i in b.indices) {
                diff = diff or (a[i].code xor b[i].code)
            }
            return diff == 0
        }

        /** Pure RFC 4648 base64url encoder (works on Android API 24+ and standard JVM). */
        fun encodeBase64UrlNoPad(data: ByteArray): String {
            val out = StringBuilder((data.size * 4 + 2) / 3)
            var i = 0
            while (i < data.size) {
                val b0 = data[i].toInt() and 0xFF
                val has1 = i + 1 < data.size
                val has2 = i + 2 < data.size
                val b1 = if (has1) data[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) data[i + 2].toInt() and 0xFF else 0
                out.append(URL_ALPHABET[b0 ushr 2])
                out.append(URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                if (has1) out.append(URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                if (has2) out.append(URL_ALPHABET[b2 and 0x3F])
                i += 3
            }
            return out.toString()
        }

        /** Pure RFC 4648 base64url decoder (handles missing `=` padding). */
        fun decodeBase64Url(input: String): ByteArray {
            val clean = input.trim().trimEnd('=')
            val out = ByteArray((clean.length * 3) / 4)
            var outIdx = 0
            var acc = 0
            var bits = 0
            for (ch in clean) {
                val v = when (ch) {
                    in 'A'..'Z' -> ch.code - 'A'.code
                    in 'a'..'z' -> ch.code - 'a'.code + 26
                    in '0'..'9' -> ch.code - '0'.code + 52
                    '-' -> 62
                    '_' -> 63
                    else -> throw IllegalArgumentException("Invalid base64url char")
                }
                acc = (acc shl 6) or v
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    if (outIdx < out.size) {
                        out[outIdx++] = ((acc ushr bits) and 0xFF).toByte()
                    }
                }
            }
            return out.copyOf(outIdx)
        }

        /** Escapes JSON strings without relying on Android JSONArray so JVM tests stay pure. */
        internal fun buildJsonStringArray(items: List<String>): String {
            val sb = StringBuilder("[")
            for ((idx, item) in items.withIndex()) {
                if (idx > 0) sb.append(',')
                sb.append('"')
                for (ch in item) {
                    when (ch) {
                        '"' -> sb.append("\\\"")
                        '\\' -> sb.append("\\\\")
                        '\b' -> sb.append("\\b")
                        '\u000C' -> sb.append("\\f")
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        else -> if (ch.code < 0x20) {
                            sb.append(String.format("\\u%04x", ch.code))
                        } else {
                            sb.append(ch)
                        }
                    }
                }
                sb.append('"')
            }
            sb.append(']')
            return sb.toString()
        }
    }

    fun fetchPrivacyStatus(): PrivacyStatus? {
        val json = call("GET", "/v1/privacy/status") ?: return null
        return PrivacyStatus(
            active = json.optBoolean("active", false),
            dismissedByHost = json.optBoolean("dismissedByHost", false),
            mode = json.optString("mode", "off")
        )
    }

    fun setPrivacyEnabled(enabled: Boolean): PrivacyStatus? {
        val body = JSONObject().put("enabled", enabled).put("mode", "black")
        val json = call("POST", "/v1/privacy/set", body) ?: return null
        return PrivacyStatus(
            active = json.optBoolean("active", false),
            dismissedByHost = json.optBoolean("dismissedByHost", false),
            mode = json.optString("mode", "black")
        )
    }

    fun pullClipboard(): String? {
        val json = call("GET", "/v1/clipboard") ?: return null
        return json.optString("text", "")
    }

    fun pushClipboard(text: String): Boolean {
        val body = JSONObject().put("text", text)
        return call("POST", "/v1/clipboard", body) != null
    }

    fun fetchDisplays(): Pair<List<DisplayEntry>, Boolean>? {
        val json = call("GET", "/v1/displays") ?: return null
        val arr = json.optJSONArray("displays") ?: JSONArray()
        val list = mutableListOf<DisplayEntry>()
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val modesJson = d.optJSONArray("supportedModes") ?: JSONArray()
            val modes = mutableListOf<DisplayModeInfo>()
            for (m in 0 until modesJson.length()) {
                val mo = modesJson.optJSONObject(m) ?: continue
                modes.add(
                    DisplayModeInfo(
                        width = mo.optInt("width", 0),
                        height = mo.optInt("height", 0),
                        refreshHz = mo.optInt("refreshHz", 60)
                    )
                )
            }
            list.add(
                DisplayEntry(
                    deviceName = d.optString("deviceName", ""),
                    friendlyName = d.optString("friendlyName", ""),
                    primary = d.optBoolean("primary", false),
                    isVirtual = d.optBoolean("isVirtual", false),
                    currentWidth = d.optInt("currentWidth", 0),
                    currentHeight = d.optInt("currentHeight", 0),
                    currentHz = d.optInt("currentHz", 60),
                    modes = modes
                )
            )
        }
        return list to json.optBoolean("hasSavedSnapshot", false)
    }

    fun setDisplayResolution(deviceName: String, width: Int, height: Int, refreshHz: Int): Boolean {
        val body = JSONObject()
            .put("deviceName", deviceName)
            .put("width", width)
            .put("height", height)
            .put("refreshHz", refreshHz)
        return call("POST", "/v1/displays/resolution", body)?.optBoolean("ok", false) == true
    }

    fun restoreDisplays(): Boolean =
        call("POST", "/v1/displays/restore", JSONObject())?.optBoolean("ok", false) == true

    fun fetchHardware(): HardwareInfo? {
        val json = call("GET", "/v1/system/hardware") ?: return null
        return HardwareInfo(
            cpuPercent = json.optInt("cpuPercent", -1),
            memoryUsedMb = json.optLong("memoryUsedMb", 0L),
            memoryTotalMb = json.optLong("memoryTotalMb", 0L),
            gpuName = json.optString("gpuName", ""),
            uptimeSeconds = json.optLong("uptimeSeconds", 0L)
        )
    }

    fun sendSas(): Boolean =
        call("POST", "/v1/system/sas", JSONObject())?.optBoolean("ok", false) == true

    fun startMicSession(): MicGrant? {
        val json = callMic("POST", "/v1/mic/session") ?: return null
        val port = json.optInt("port", 0)
        val token = json.optString("token", "")
        if (port <= 0 || token.length != 43) return null
        return MicGrant(
            port = port,
            token = token,
            virtualCableDetected = json.optBoolean("virtualCableDetected", false),
            selectedDevice = json.optString("selectedDevice", "")
        )
    }

    fun stopMicSession(): Boolean = callMic("POST", "/v1/mic/stop") != null

    private fun callMic(method: String, path: String): JSONObject? {
        val hello = generateNonce()
        val chConn = open("http://$hostAddress:$port/v1/mic/challenge", "GET")
        val challenge = try {
            chConn.setRequestProperty("x-qg-mic-nonce", hello)
            chConn.setRequestProperty(
                "x-qg-mic-proof",
                computeProofWithPrefix("qg-mic-v1", controlCode, listOf("hello", hello))
            )
            if (chConn.responseCode != 200) return null
            val json = JSONObject(readStream(chConn))
            val c = json.optString("challenge", "")
            val p = json.optString("proof", "")
            val expected = computeProofWithPrefix("qg-mic-v1", controlCode, listOf("ready", hello, c))
            if (c.length == 43 && constantTimeEquals(p, expected)) c else null
        } catch (_: Exception) {
            null
        } finally {
            chConn.disconnect()
        } ?: return null

        val conn = open("http://$hostAddress:$port$path", method)
        return try {
            conn.setRequestProperty("x-qg-mic-nonce", challenge)
            conn.setRequestProperty(
                "x-qg-mic-proof",
                computeProofWithPrefix("qg-mic-v1", controlCode, listOf("$method:$path", challenge))
            )
            if (method == "POST") {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
            }
            if (conn.responseCode !in 200..299) return null
            val json = JSONObject(readStream(conn))
            val proof = json.optString("proof", "")
            val expected = computeProofWithPrefix("qg-mic-v1", controlCode, listOf("ok", challenge, path))
            if (constantTimeEquals(proof, expected)) json else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject? {
        val challenge = fetchChallenge() ?: return null
        val conn = open("http://$hostAddress:$port$path", method)
        return try {
            conn.setRequestProperty("x-qg-ctrl-nonce", challenge)
            conn.setRequestProperty("x-qg-ctrl-proof", computeProof(controlCode, listOf("$method:$path", challenge)))
            if (method == "POST") {
                val payload = (body ?: JSONObject()).toString().toByteArray(StandardCharsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val text = readStream(conn)
            val json = JSONObject(text)
            val proof = json.optString("proof", "")
            val expected = computeProof(controlCode, listOf("ok", challenge, path))
            if (constantTimeEquals(proof, expected)) json else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchChallenge(): String? {
        val hello = generateNonce()
        val conn = open("http://$hostAddress:$port/v1/ctrl/challenge", "GET")
        return try {
            conn.setRequestProperty("x-qg-ctrl-nonce", hello)
            conn.setRequestProperty("x-qg-ctrl-proof", computeProof(controlCode, listOf("hello", hello)))
            if (conn.responseCode != 200) return null
            val json = JSONObject(readStream(conn))
            val challenge = json.optString("challenge", "")
            val proof = json.optString("proof", "")
            val expected = computeProof(controlCode, listOf("ready", hello, challenge))
            if (challenge.length == 43 && constantTimeEquals(proof, expected)) challenge else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3000
            readTimeout = 4000
            instanceFollowRedirects = false
            useCaches = false
        }

    private fun readStream(conn: HttpURLConnection): String =
        BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { it.readText() }
}
