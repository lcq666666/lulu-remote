// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import libtailscale.Application
import libtailscale.InputStream
import libtailscale.Libtailscale
import libtailscale.NotificationCallback
import libtailscale.NotificationManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the embedded `libtailscale` Go runtime, network change callbacks,
 * notification watcher, and [LuluMeshVpnService] lifecycle on Android.
 */
object LuluMeshManager {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var appInstance: Application? = null

    @Volatile
    private var notifManager: NotificationManager? = null

    @Volatile
    private var vpnActive: Boolean = false

    @Volatile
    private var latestAuthUrl: String = ""

    @Volatile
    private var lastControlUrl: String = ""

    @Volatile
    private var lastSelfIp: String = ""

    @Volatile
    private var lastConnected: Boolean = false

    @Volatile
    private var cachedDefaultNetwork: Network? = null

    @Volatile
    private var underlyingNetworkListener: ((Network?) -> Unit)? = null

    private var appContextRef: Context? = null

    fun isAvailable(): Boolean = try {
        Class.forName("libtailscale.Libtailscale")
        true
    } catch (_: Throwable) {
        false
    }

    fun isConnectedCached(): Boolean = lastConnected && lastSelfIp.isNotEmpty()

    fun selfIpCached(): String = lastSelfIp

    fun currentUnderlyingNetwork(): Network? = cachedDefaultNetwork

    fun setUnderlyingNetworkListener(listener: ((Network?) -> Unit)?) {
        underlyingNetworkListener = listener
        listener?.invoke(cachedDefaultNetwork)
    }

    fun onVpnActiveChanged(active: Boolean) {
        vpnActive = active
        if (!active) {
            lastConnected = false
        }
    }

    fun onVpnRevoked() {
        vpnActive = false
        lastConnected = false
        ioExecutor.execute {
            try {
                callLocalApi(
                    method = "PATCH",
                    endpoint = "/localapi/v0/prefs",
                    body = LuluMeshStatusParser.buildMaskedPrefsJson(wantRunning = false),
                )
            } catch (_: Throwable) {
            }
        }
    }

    @Synchronized
    fun ensureInitialized(context: Context): Boolean {
        if (!isAvailable()) return false
        appContextRef = context.applicationContext
        if (initialized.compareAndSet(false, true)) {
            val appCtx = context.applicationContext
            val dataDir = File(appCtx.filesDir, "tailscale").apply { mkdirs() }
            val cipher = TailscaleStateCipher(appCtx)
            val tsAppCtx = LuluTailscaleAppContext(
                context = appCtx,
                stateCipher = cipher,
                activeNetworkProvider = { cachedDefaultNetwork },
            )
            registerNetworkCallback(appCtx)
            val app = Libtailscale.start(dataDir.absolutePath, "", false, tsAppCtx)
            appInstance = app
            startNotificationWatcher(app)
        }
        return appInstance != null
    }

    fun fetchStatusAsync(context: Context, callback: (Map<String, Any?>) -> Unit) {
        ioExecutor.execute {
            val map = fetchStatusSync(context)
            callback(map)
        }
    }

    fun connectAsync(
        context: Context,
        controlUrl: String,
        authKey: String,
        hostname: String,
        callback: (Map<String, Any?>) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                if (!ensureInitialized(context)) {
                    callback(
                        LuluMeshStatusParser.MeshSnapshot(
                            available = false,
                            error = "内置 Tailscale 引擎未加载。",
                        ).toFlutterMap(),
                    )
                    return@execute
                }
                val cleanControl = controlUrl.trim()
                val cleanKey = authKey.trim()
                val cleanHost = hostname.trim()
                lastControlUrl = cleanControl

                // Start the Android VpnService so Go can establish the TUN device.
                startVpnService(context)

                if (cleanKey.isNotEmpty()) {
                    val startBody = LuluMeshStatusParser.buildStartOptionsJson(
                        authKey = cleanKey,
                        controlUrl = if (cleanControl.isNotEmpty()) cleanControl else null,
                        hostname = cleanHost.ifEmpty { null },
                    )
                    callLocalApi("POST", "/localapi/v0/start", startBody, timeoutMs = 15000)
                } else {
                    val prefsBody = LuluMeshStatusParser.buildMaskedPrefsJson(
                        wantRunning = true,
                        controlUrl = cleanControl,
                        hostname = cleanHost.ifEmpty { null },
                    )
                    callLocalApi("PATCH", "/localapi/v0/prefs", prefsBody, timeoutMs = 10000)
                }

                // Give the state machine a brief window to transition and emit BrowseToURL if NeedsLogin.
                Thread.sleep(500)
                var snapshot = querySnapshot()
                if (cleanKey.isEmpty() &&
                    (snapshot.backendState == "NeedsLogin" || snapshot.backendState == "Stopped") &&
                    snapshot.authUrl.isEmpty()
                ) {
                    callLocalApi("POST", "/localapi/v0/login-interactive", null, timeoutMs = 10000)
                    for (attempt in 0 until 12) {
                        Thread.sleep(350)
                        snapshot = querySnapshot()
                        if (snapshot.authUrl.isNotEmpty() || snapshot.backendState == "Running") {
                            break
                        }
                    }
                }
                updateCachedState(snapshot)
                callback(snapshot.toFlutterMap())
            } catch (t: Throwable) {
                callback(
                    LuluMeshStatusParser.MeshSnapshot(
                        available = isAvailable(),
                        vpnActive = vpnActive,
                        controlUrl = lastControlUrl,
                        error = t.message ?: "启动内置组网失败。",
                    ).toFlutterMap(),
                )
            }
        }
    }

    fun disconnectAsync(context: Context, callback: (Map<String, Any?>) -> Unit) {
        ioExecutor.execute {
            try {
                if (appInstance != null) {
                    callLocalApi(
                        method = "PATCH",
                        endpoint = "/localapi/v0/prefs",
                        body = LuluMeshStatusParser.buildMaskedPrefsJson(wantRunning = false),
                        timeoutMs = 8000,
                    )
                }
                stopVpnService(context)
                vpnActive = false
                lastConnected = false
                callback(fetchStatusSync(context))
            } catch (t: Throwable) {
                callback(
                    LuluMeshStatusParser.MeshSnapshot(
                        available = isAvailable(),
                        vpnActive = false,
                        error = t.message ?: "断开内置组网失败。",
                    ).toFlutterMap(),
                )
            }
        }
    }

    fun logoutAsync(context: Context, callback: (Map<String, Any?>) -> Unit) {
        ioExecutor.execute {
            try {
                if (appInstance != null) {
                    callLocalApi("POST", "/localapi/v0/logout", null, timeoutMs = 10000)
                }
                latestAuthUrl = ""
                stopVpnService(context)
                vpnActive = false
                lastConnected = false
                lastSelfIp = ""
                callback(fetchStatusSync(context))
            } catch (t: Throwable) {
                callback(
                    LuluMeshStatusParser.MeshSnapshot(
                        available = isAvailable(),
                        vpnActive = false,
                        error = t.message ?: "退出内置组网账号失败。",
                    ).toFlutterMap(),
                )
            }
        }
    }

    private fun fetchStatusSync(context: Context): Map<String, Any?> {
        if (!isAvailable()) {
            return LuluMeshStatusParser.MeshSnapshot(
                available = false,
                backendState = "Unavailable",
            ).toFlutterMap()
        }
        // Only start Go backend eagerly if already initialized; otherwise report ready-stopped
        // so LAN-only users incur zero background Go overhead until they open Built-in Mesh.
        if (appInstance == null) {
            return LuluMeshStatusParser.MeshSnapshot(
                available = true,
                backendState = "Stopped",
                vpnActive = false,
                controlUrl = lastControlUrl,
            ).toFlutterMap()
        }
        return try {
            val snapshot = querySnapshot()
            updateCachedState(snapshot)
            snapshot.toFlutterMap()
        } catch (t: Throwable) {
            LuluMeshStatusParser.MeshSnapshot(
                available = true,
                vpnActive = vpnActive,
                controlUrl = lastControlUrl,
                error = t.message,
            ).toFlutterMap()
        }
    }

    private fun querySnapshot(): LuluMeshStatusParser.MeshSnapshot {
        val raw = callLocalApi("GET", "/localapi/v0/status", null, timeoutMs = 6000)
        return LuluMeshStatusParser.parseStatusJson(
            rawJson = raw,
            vpnActive = vpnActive,
            controlUrl = lastControlUrl,
            notifyAuthUrl = latestAuthUrl,
        )
    }

    private fun updateCachedState(snapshot: LuluMeshStatusParser.MeshSnapshot) {
        lastSelfIp = snapshot.selfIp
        lastConnected = snapshot.backendState == "Running" && snapshot.selfIp.isNotEmpty()
        if (lastConnected) {
            latestAuthUrl = ""
        }
    }

    private fun callLocalApi(
        method: String,
        endpoint: String,
        body: String?,
        timeoutMs: Long = 10000L,
    ): String {
        val app = appInstance ?: throw IllegalStateException("内置组网尚未初始化。")
        val stream = body?.let { ByteArrayInputStreamAdapter(it.toByteArray(Charsets.UTF_8)) }
        val response = app.callLocalAPI(timeoutMs, method, endpoint, stream)
        val bytes = response.bodyBytes() ?: ByteArray(0)
        val text = String(bytes, Charsets.UTF_8)
        if (response.statusCode() >= 400) {
            throw IllegalStateException(
                text.trim().ifEmpty { "Tailscale LocalAPI 返回 HTTP ${response.statusCode()}" },
            )
        }
        return text
    }

    private fun startNotificationWatcher(app: Application) {
        try {
            // NotifyInitialState = 2 | NotifyInitialPrefs = 4
            notifManager = app.watchNotifications(
                6L,
                object : NotificationCallback {
                    override fun onNotify(data: ByteArray?) {
                        if (data == null || data.isEmpty()) return
                        val json = String(data, Charsets.UTF_8)
                        val browseUrl = LuluMeshStatusParser.extractBrowseToUrl(json)
                        if (!browseUrl.isNullOrEmpty()) {
                            latestAuthUrl = browseUrl
                        }
                    }
                },
            )
        } catch (_: Throwable) {
            // Status polling still works even if notification watch is unavailable.
        }
    }

    private fun startVpnService(context: Context) {
        val intent = Intent(context.applicationContext, LuluMeshVpnService::class.java).apply {
            action = LuluMeshVpnService.ACTION_START_VPN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.applicationContext.startForegroundService(intent)
        } else {
            context.applicationContext.startService(intent)
        }
    }

    private fun stopVpnService(context: Context) {
        val intent = Intent(context.applicationContext, LuluMeshVpnService::class.java).apply {
            action = LuluMeshVpnService.ACTION_STOP_VPN
        }
        context.applicationContext.startService(intent)
    }

    private fun registerNetworkCallback(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        cachedDefaultNetwork = network
                        underlyingNetworkListener?.invoke(network)
                        notifyNetworkChanged(cm, network)
                    }

                    override fun onLinkPropertiesChanged(
                        network: Network,
                        linkProperties: LinkProperties,
                    ) {
                        cachedDefaultNetwork = network
                        underlyingNetworkListener?.invoke(network)
                        notifyLinkProperties(network, linkProperties)
                    }

                    override fun onLost(network: Network) {
                        if (cachedDefaultNetwork == network) {
                            cachedDefaultNetwork = null
                            underlyingNetworkListener?.invoke(null)
                            try {
                                Libtailscale.onAndroidNetworkChanged("", 0L, "", "")
                            } catch (_: Throwable) {
                            }
                        }
                    }
                },
            )
            val active = cm.activeNetwork
            if (active != null) {
                cachedDefaultNetwork = active
                notifyNetworkChanged(cm, active)
            }
        } catch (_: Throwable) {
            // Keep running even if ConnectivityManager denies callback.
        }
    }

    private fun notifyNetworkChanged(cm: ConnectivityManager, network: Network) {
        val lp = try {
            cm.getLinkProperties(network)
        } catch (_: Throwable) {
            null
        } ?: return
        notifyLinkProperties(network, lp)
    }

    private fun notifyLinkProperties(network: Network, lp: LinkProperties) {
        val ifname = lp.interfaceName ?: ""
        val dnsServers = lp.dnsServers.mapNotNull { it.hostAddress }.joinToString(" ")
        val domains = lp.domains?.trim() ?: ""
        val dnsConfig = if (domains.isNotEmpty()) "$dnsServers\n$domains" else dnsServers
        val gateway = lp.routes.firstOrNull { it.isDefaultRoute }?.gateway?.hostAddress ?: ""
        try {
            Libtailscale.onAndroidNetworkChanged(ifname, network.networkHandle, gateway, dnsConfig)
        } catch (_: Throwable) {
        }
    }
}

/**
 * Adapts a UTF-8 JSON [ByteArray] to `libtailscale.InputStream`.
 * Returning `null` on EOF terminates `adaptInputStream` cleanly in Go.
 */
private class ByteArrayInputStreamAdapter(private val data: ByteArray) : InputStream {
    private var sent = false

    override fun read(): ByteArray? {
        if (sent) return null
        sent = true
        return data
    }

    override fun close() {
        sent = true
    }
}
