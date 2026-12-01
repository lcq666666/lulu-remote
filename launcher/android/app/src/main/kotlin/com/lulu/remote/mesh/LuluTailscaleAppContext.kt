// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.content.Context
import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import libtailscale.AppContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.NetworkInterface
import java.util.Collections

/**
 * Implements `libtailscale.AppContext` (BSD-3-Clause Tailscale Go Android engine)
 * for LULU Remote's embedded single-APK mesh networking.
 */
class LuluTailscaleAppContext(
    private val context: Context,
    private val stateCipher: TailscaleStateCipher,
    private val activeNetworkProvider: () -> Network?,
) : AppContext {

    companion object {
        private const val TAG = "LuluTailscale"
    }

    /** Must match Go's `syspolicy.ErrNoSuchKey.Error()` string ("no such key"). */
    private class NoSuchKeyException : Exception("no such key")

    override fun log(tag: String?, logLine: String?) {
        if (!logLine.isNullOrBlank()) {
            Log.d(tag?.ifBlank { TAG } ?: TAG, logLine)
        }
    }

    override fun encryptToPref(prefKey: String?, plaintext: String?) {
        if (prefKey.isNullOrEmpty()) return
        stateCipher.encryptToPref(prefKey, plaintext ?: "")
    }

    override fun decryptFromPref(prefKey: String?): String {
        if (prefKey.isNullOrEmpty()) return ""
        return stateCipher.decryptFromPref(prefKey)
    }

    override fun getStateStoreKeysJSON(): String = stateCipher.stateStoreKeysJson()

    override fun getOSVersion(): String = "${Build.VERSION.RELEASE} [nogoogle]"

    override fun getSDKInt(): Long = Build.VERSION.SDK_INT.toLong()

    override fun getDeviceName(): String {
        val manufacturer = (Build.MANUFACTURER ?: "").trim()
        val model = (Build.MODEL ?: "Android").trim()
        return if (manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true)) {
            "$manufacturer $model"
        } else {
            model
        }
    }

    override fun getInstallSource(): String = "lulu-remote-gpl"

    override fun shouldUseGoogleDNSFallback(): Boolean = false

    override fun isChromeOS(): Boolean =
        context.packageManager.hasSystemFeature("android.hardware.type.pc")

    override fun isClientLoggingEnabled(): Boolean = false

    override fun getInterfacesAsJson(): String {
        val out = JSONArray()
        val interfaces = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (_: Throwable) {
            emptyList()
        }
        for (nif in interfaces) {
            try {
                val obj = JSONObject().apply {
                    put("name", nif.name ?: "")
                    put("index", nif.index)
                    put("mtu", nif.mtu)
                    put("up", nif.isUp)
                    put("broadcast", nif.supportsMulticast())
                    put("loopback", nif.isLoopback)
                    put("pointToPoint", nif.isPointToPoint)
                    put("multicast", nif.supportsMulticast())
                }
                val addrs = JSONArray()
                for (ia in nif.interfaceAddresses) {
                    val hostAddr = ia.address?.hostAddress ?: continue
                    addrs.put(
                        JSONObject().apply {
                            put("ip", hostAddr)
                            put("prefixLen", ia.networkPrefixLength.toInt())
                        },
                    )
                }
                obj.put("addrs", addrs)
                out.put(obj)
            } catch (_: Throwable) {
                // Skip unreadable transient interfaces.
            }
        }
        return out.toString()
    }

    @Throws(Exception::class)
    override fun getSyspolicyStringValue(key: String?): String {
        throw NoSuchKeyException()
    }

    @Throws(Exception::class)
    override fun getSyspolicyBooleanValue(key: String?): Boolean {
        throw NoSuchKeyException()
    }

    @Throws(Exception::class)
    override fun getSyspolicyStringArrayJSONValue(key: String?): String {
        throw NoSuchKeyException()
    }

    override fun hardwareAttestationKeySupported(): Boolean = false

    @Throws(Exception::class)
    override fun hardwareAttestationKeyCreate(): String {
        throw UnsupportedOperationException("Hardware attestation disabled")
    }

    @Throws(Exception::class)
    override fun hardwareAttestationKeyRelease(id: String?) {}

    @Throws(Exception::class)
    override fun hardwareAttestationKeyPublic(id: String?): ByteArray {
        throw UnsupportedOperationException("Hardware attestation disabled")
    }

    @Throws(Exception::class)
    override fun hardwareAttestationKeySign(id: String?, data: ByteArray?): ByteArray {
        throw UnsupportedOperationException("Hardware attestation disabled")
    }

    @Throws(Exception::class)
    override fun hardwareAttestationKeyLoad(id: String?) {
        throw UnsupportedOperationException("Hardware attestation disabled")
    }

    override fun bindSocketToNetwork(fd: Int): Boolean {
        val network = activeNetworkProvider() ?: return false
        return try {
            ParcelFileDescriptor.adoptFd(fd).use { pfd ->
                try {
                    network.bindSocket(pfd.fileDescriptor)
                    true
                } finally {
                    // Detach so Go keeps ownership of the fd.
                    pfd.detachFd()
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    override fun getUserCACertsPEM(): ByteArray = ByteArray(0)
}
