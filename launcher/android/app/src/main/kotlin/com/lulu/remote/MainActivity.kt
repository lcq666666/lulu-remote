// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.VpnService
import com.lulu.remote.mesh.LuluEasyTierIpcClient
import com.lulu.remote.mesh.LuluMeshIpcClient
import com.lulu.remote.stream.LanSunshineDiscovery
import com.lulu.remote.stream.MoonlightBridge
import com.lulu.remote.stream.StreamActivity
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    companion object {
        private const val REQ_BUILTIN_STREAM = 47991
        private const val REQ_VPN_PREPARE = 47992
        private const val REQ_EASYTIER_VPN_PREPARE = 47993
    }

    private val channel = "lulu.remote/launch"
    private val meshChannel = "lulu.remote/mesh"
    private val easyTierChannel = "lulu.remote/easytier"
    private var pendingStreamResult: MethodChannel.Result? = null
    private var pendingVpnConnect: PendingVpnConnect? = null
    private var pendingEasyTierConnect: PendingEasyTierConnect? = null

    private data class PendingVpnConnect(
        val controlUrl: String,
        val authKey: String,
        val hostname: String,
        val result: MethodChannel.Result,
    )

    private data class PendingEasyTierConnect(
        val networkName: String,
        val networkSecret: String,
        val hostname: String,
        val customPeers: List<String>,
        val result: MethodChannel.Result,
    )

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "lulu.remote/activation")
            .setMethodCallHandler { call, result ->
                if (call.method == "readAndroidId") {
                    result.success(
                        android.provider.Settings.Secure.getString(
                            contentResolver,
                            android.provider.Settings.Secure.ANDROID_ID,
                        ),
                    )
                } else {
                    result.notImplemented()
                }
            }

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, meshChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "status" -> {
                        LuluMeshIpcClient.status(this) { map ->
                            result.success(map)
                        }
                    }
                    "connect" -> {
                        val controlUrl = call.argument<String>("controlUrl") ?: ""
                        val authKey = call.argument<String>("authKey") ?: ""
                        val hostname = call.argument<String>("hostname") ?: ""
                        if (!LuluMeshIpcClient.isPackaged()) {
                            result.success(
                                mapOf(
                                    "available" to false,
                                    "backendState" to "Unavailable",
                                    "vpnActive" to false,
                                    "error" to "当前安装包未内置 Tailscale 组网内核。",
                                ),
                            )
                            return@setMethodCallHandler
                        }
                        val prepareIntent = try {
                            VpnService.prepare(this)
                        } catch (t: Throwable) {
                            result.success(
                                mapOf(
                                    "available" to true,
                                    "backendState" to "Stopped",
                                    "vpnActive" to false,
                                    "error" to (t.message ?: "无法申请系统 VPN 权限。"),
                                ),
                            )
                            return@setMethodCallHandler
                        }
                        if (prepareIntent != null) {
                            if (pendingVpnConnect != null) {
                                result.success(
                                    mapOf(
                                        "available" to true,
                                        "backendState" to "Stopped",
                                        "vpnActive" to false,
                                        "error" to "正在等待系统 VPN 授权确认。",
                                    ),
                                )
                                return@setMethodCallHandler
                            }
                            pendingVpnConnect = PendingVpnConnect(controlUrl, authKey, hostname, result)
                            @Suppress("DEPRECATION")
                            startActivityForResult(prepareIntent, REQ_VPN_PREPARE)
                        } else {
                            connectTailscaleMutuallyExclusive(controlUrl, authKey, hostname, result)
                        }
                    }
                    "disconnect" -> {
                        LuluMeshIpcClient.disconnect(this) { map ->
                            result.success(map)
                        }
                    }
                    "logout" -> {
                        LuluMeshIpcClient.logout(this) { map ->
                            result.success(map)
                        }
                    }
                    else -> result.notImplemented()
                }
            }

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, easyTierChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "status" -> {
                        LuluEasyTierIpcClient.status(this) { map ->
                            result.success(map)
                        }
                    }
                    "connect" -> {
                        val networkName = call.argument<String>("networkName") ?: ""
                        val networkSecret = call.argument<String>("networkSecret") ?: ""
                        val hostname = call.argument<String>("hostname") ?: ""
                        val customPeers = (call.argument<List<*>>("customPeers") ?: emptyList<Any>())
                            .mapNotNull { it?.toString() }
                        if (!LuluEasyTierIpcClient.isPackaged(this)) {
                            result.success(
                                mapOf(
                                    "available" to false,
                                    "running" to false,
                                    "vpnActive" to false,
                                    "error" to "当前安装包未内置 EasyTier 组网内核。",
                                ),
                            )
                            return@setMethodCallHandler
                        }
                        val prepareIntent = try {
                            VpnService.prepare(this)
                        } catch (t: Throwable) {
                            result.success(
                                mapOf(
                                    "available" to true,
                                    "running" to false,
                                    "vpnActive" to false,
                                    "error" to (t.message ?: "无法申请系统 VPN 权限。"),
                                ),
                            )
                            return@setMethodCallHandler
                        }
                        if (prepareIntent != null) {
                            if (pendingEasyTierConnect != null) {
                                result.success(
                                    mapOf(
                                        "available" to true,
                                        "running" to false,
                                        "vpnActive" to false,
                                        "error" to "正在等待系统 VPN 授权确认。",
                                    ),
                                )
                                return@setMethodCallHandler
                            }
                            pendingEasyTierConnect = PendingEasyTierConnect(
                                networkName,
                                networkSecret,
                                hostname,
                                customPeers,
                                result,
                            )
                            @Suppress("DEPRECATION")
                            startActivityForResult(prepareIntent, REQ_EASYTIER_VPN_PREPARE)
                        } else {
                            connectEasyTierMutuallyExclusive(
                                networkName,
                                networkSecret,
                                hostname,
                                customPeers,
                                result,
                            )
                        }
                    }
                    "disconnect" -> {
                        LuluEasyTierIpcClient.disconnect(this) { map ->
                            result.success(map)
                        }
                    }
                    else -> result.notImplemented()
                }
            }

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getLaunchUrlQueryParameters" -> {
                        val params = try {
                            MoonlightBridge.nativeGetLaunchUrlQueryParameters()
                        } catch (_: Throwable) {
                            ""
                        }
                        result.success(params)
                    }
                    "discoverLanHosts" -> {
                        val timeoutMs = (call.argument<Int>("timeoutMs") ?: 850).toLong()
                        LanSunshineDiscovery.discover(this, timeoutMs) { hosts ->
                            result.success(hosts)
                        }
                    }
                    "launchBuiltInStream" -> {
                        if (pendingStreamResult != null) {
                            result.success(mapOf("ok" to false, "error" to "已有远程会话正在运行。"))
                            return@setMethodCallHandler
                        }
                        val intent = Intent(this, StreamActivity::class.java).apply {
                            putExtra(StreamActivity.EXTRA_DEVICE_ID, call.argument<String>("deviceId") ?: "")
                            putExtra(StreamActivity.EXTRA_DEVICE_NAME, call.argument<String>("deviceName") ?: "")
                            putExtra(StreamActivity.EXTRA_ADDRESS, call.argument<String>("address") ?: "")
                            putExtra(StreamActivity.EXTRA_APP_VERSION, call.argument<String>("appVersion") ?: "")
                            putExtra(StreamActivity.EXTRA_GFE_VERSION, call.argument<String>("gfeVersion"))
                            putExtra(StreamActivity.EXTRA_RTSP_URL, call.argument<String>("rtspSessionUrl"))
                            putExtra(StreamActivity.EXTRA_CODEC_SUPPORT, call.argument<Int>("serverCodecModeSupport") ?: 1)
                            putExtra(StreamActivity.EXTRA_WIDTH, call.argument<Int>("width") ?: 1920)
                            putExtra(StreamActivity.EXTRA_HEIGHT, call.argument<Int>("height") ?: 1080)
                            putExtra(StreamActivity.EXTRA_FPS, call.argument<Int>("fps") ?: 60)
                            putExtra(StreamActivity.EXTRA_BITRATE, call.argument<Int>("bitrateKbps") ?: 15000)
                            putExtra(StreamActivity.EXTRA_RI_KEY_HEX, call.argument<String>("riKeyHex") ?: "")
                            putExtra(StreamActivity.EXTRA_RI_KEY_ID, call.argument<Int>("riKeyId") ?: 1)
                            putExtra(StreamActivity.EXTRA_SAVE_PREVIEW, call.argument<Boolean>("savePreview") ?: false)
                            putExtra(StreamActivity.EXTRA_PREVIEW_PATH, call.argument<String>("previewPath"))
                            putExtra(StreamActivity.EXTRA_CODEC_PREFERENCE, call.argument<String>("codecPreference") ?: "auto")
                            putExtra(StreamActivity.EXTRA_QUALITY_PRESET_ID, call.argument<String>("qualityPresetId") ?: "office1080")
                            putExtra(StreamActivity.EXTRA_VIEW_ONLY, call.argument<Boolean>("viewOnly") ?: false)
                            putExtra(StreamActivity.EXTRA_CUSTOM_SHORTCUTS_JSON, call.argument<String>("customShortcutsJson"))
                            putExtra(StreamActivity.EXTRA_UNLOCK_SECRET, call.argument<String>("unlockSecret"))
                            putExtra(StreamActivity.EXTRA_AUTO_UNLOCK, call.argument<Boolean>("autoUnlock") ?: false)
                            putExtra(StreamActivity.EXTRA_HOST_LOCKED, call.argument<Boolean>("hostLocked") ?: false)
                            putExtra(StreamActivity.EXTRA_CAN_LOCK_HOST, call.argument<Boolean>("canLockHost") ?: false)
                            putExtra(StreamActivity.EXTRA_CONTROL_CODE, call.argument<String>("controlCode"))
                            putExtra(StreamActivity.EXTRA_AUTO_RECONNECT_ATTEMPT, call.argument<Int>("autoReconnectAttempt") ?: 0)
                        }
                        pendingStreamResult = result
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQ_BUILTIN_STREAM)
                    }
                    "isMoonlightInstalled" -> {
                        result.success(isBuiltInStreamReady())
                    }
                    "androidConnectionApps" -> result.success(
                        mapOf(
                            "builtinStream" to isBuiltInStreamReady(),
                            "builtinMesh" to LuluMeshIpcClient.isPackaged(),
                            "builtinMeshConnected" to LuluMeshIpcClient.isConnectedCached(),
                            "builtinMeshIp" to LuluMeshIpcClient.selfIpCached(),
                            "builtinEasyTier" to LuluEasyTierIpcClient.isPackaged(this),
                            "builtinEasyTierConnected" to LuluEasyTierIpcClient.isConnectedCached(),
                            "builtinEasyTierIp" to LuluEasyTierIpcClient.selfIpCached(),
                            "tailscale" to (packageManager.getLaunchIntentForPackage("com.tailscale.ipn") != null),
                            "zerotier" to (packageManager.getLaunchIntentForPackage("com.zerotier.one") != null),
                            "natpierce" to (packageManager.getLaunchIntentForPackage("com.natpierce.natpierce") != null),
                        ),
                    )
                    "openMoonlight" -> result.success(
                        openMoonlight(packageManager.getLaunchIntentForPackage("com.limelight")),
                    )
                    "launchShortcut" -> {
                        val uuid = call.argument<String>("uuid") ?: ""
                        val appName = call.argument<String>("appName") ?: ""
                        val appId = call.argument<Int>("appId")
                        result.success(launchShortcut(uuid, appName, appId))
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun isBuiltInStreamReady(): Boolean = try {
        MoonlightBridge.nativeGetLaunchUrlQueryParameters().isNotEmpty()
    } catch (_: Throwable) {
        false
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_VPN_PREPARE) {
            val pending = pendingVpnConnect
            pendingVpnConnect = null
            if (pending != null) {
                if (resultCode == Activity.RESULT_OK) {
                    connectTailscaleMutuallyExclusive(
                        pending.controlUrl,
                        pending.authKey,
                        pending.hostname,
                        pending.result,
                    )
                } else {
                    pending.result.success(
                        mapOf(
                            "available" to true,
                            "backendState" to "Stopped",
                            "vpnActive" to false,
                            "error" to "已取消系统 VPN 授权。跨网连接需同意建立 VPN 隧道；同局域网无需开启。",
                        ),
                    )
                }
            }
            return
        }
        if (requestCode == REQ_EASYTIER_VPN_PREPARE) {
            val pending = pendingEasyTierConnect
            pendingEasyTierConnect = null
            if (pending != null) {
                if (resultCode == Activity.RESULT_OK) {
                    connectEasyTierMutuallyExclusive(
                        pending.networkName,
                        pending.networkSecret,
                        pending.hostname,
                        pending.customPeers,
                        pending.result,
                    )
                } else {
                    pending.result.success(
                        mapOf(
                            "available" to true,
                            "running" to false,
                            "vpnActive" to false,
                            "error" to "已取消系统 VPN 授权。跨网连接需同意建立 VPN 隧道；同局域网无需开启。",
                        ),
                    )
                }
            }
            return
        }
        if (requestCode == REQ_BUILTIN_STREAM) {
            val callback = pendingStreamResult
            pendingStreamResult = null
            if (callback != null) {
                val error = data?.getStringExtra(StreamActivity.RESULT_EXTRA_ERROR)
                val previewSaved = data?.getBooleanExtra(StreamActivity.RESULT_EXTRA_PREVIEW_SAVED, false) ?: false
                val reconnectPresetId = data?.getStringExtra(StreamActivity.RESULT_EXTRA_RECONNECT_PRESET_ID)
                val reconnectCodec = data?.getStringExtra(StreamActivity.RESULT_EXTRA_RECONNECT_CODEC)
                val lockHostOnExit = data?.getBooleanExtra(StreamActivity.RESULT_EXTRA_LOCK_HOST_ON_EXIT, false) ?: false
                val autoReconnect = data?.getBooleanExtra(StreamActivity.RESULT_EXTRA_AUTO_RECONNECT, false) ?: false
                callback.success(
                    mapOf(
                        "ok" to (resultCode == Activity.RESULT_OK && error == null),
                        "error" to error,
                        "previewSaved" to previewSaved,
                        "reconnectPresetId" to reconnectPresetId,
                        "reconnectCodec" to reconnectCodec,
                        "lockHostOnExit" to lockHostOnExit,
                        "autoReconnect" to autoReconnect,
                    ),
                )
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun connectTailscaleMutuallyExclusive(
        controlUrl: String,
        authKey: String,
        hostname: String,
        result: MethodChannel.Result,
    ) {
        val launchTailscale = {
            LuluMeshIpcClient.connect(this, controlUrl, authKey, hostname) { map ->
                result.success(map)
            }
        }
        if (LuluEasyTierIpcClient.isConnectedCached()) {
            LuluEasyTierIpcClient.disconnect(this) { launchTailscale() }
        } else {
            launchTailscale()
        }
    }

    private fun connectEasyTierMutuallyExclusive(
        networkName: String,
        networkSecret: String,
        hostname: String,
        customPeers: List<String>,
        result: MethodChannel.Result,
    ) {
        val launchEasyTier = {
            LuluEasyTierIpcClient.connect(
                this,
                networkName,
                networkSecret,
                hostname,
                customPeers,
            ) { map ->
                result.success(map)
            }
        }
        if (LuluMeshIpcClient.isConnectedCached()) {
            LuluMeshIpcClient.disconnect(this) { launchEasyTier() }
        } else {
            launchEasyTier()
        }
    }

    private fun launchShortcut(uuid: String, appName: String, appId: Int?): Boolean {
        val intent = Intent().apply {
            component = ComponentName("com.limelight", "com.limelight.ShortcutTrampoline")
            putExtra("UUID", uuid)
            putExtra("AppName", appName)
            if (appId != null) putExtra("AppId", appId.toString())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return openMoonlight(intent)
    }

    private fun openMoonlight(intent: Intent?): Boolean {
        if (intent == null) return false
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
