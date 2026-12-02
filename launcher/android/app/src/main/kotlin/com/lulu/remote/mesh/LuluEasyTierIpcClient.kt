// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Main-process IPC client for talking to [LuluEasyTierVpnService] running inside
 * the isolated `:easytier` process.
 *
 * Never calls `System.loadLibrary("easytier_android_jni")` in the Flutter UI
 * process so Tokio / Rust threads stay strictly isolated from Flutter/Dart AOT.
 */
object LuluEasyTierIpcClient {

    const val MSG_STATUS = 1
    const val MSG_CONNECT = 2
    const val MSG_DISCONNECT = 3
    const val MSG_REPLY = 100

    const val KEY_REQ_ID = "reqId"
    const val KEY_NETWORK_NAME = "networkName"
    const val KEY_NETWORK_SECRET = "networkSecret"
    const val KEY_HOSTNAME = "hostname"
    const val KEY_CUSTOM_PEERS = "customPeers"
    const val KEY_SNAPSHOT_JSON = "snapshotJson"

    private const val IPC_TIMEOUT_MS = 28000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val nextReqId = AtomicInteger(1)
    private val pendingCallbacks = ConcurrentHashMap<Int, (EasyTierStatusParser.Snapshot) -> Unit>()
    private val queuedRequests = mutableListOf<PendingSend>()

    private data class PendingSend(
        val what: Int,
        val data: Bundle,
        val reqId: Int,
    )

    @Volatile
    private var serviceMessenger: Messenger? = null

    @Volatile
    private var bindingInProgress = false

    @Volatile
    private var cachedConnected = false

    @Volatile
    private var cachedSelfIp = ""

    @Volatile
    private var appContextRef: Context? = null

    private val replyMessenger = Messenger(
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what != MSG_REPLY) return
                val reqId = msg.arg1
                val json = msg.data?.getString(KEY_SNAPSHOT_JSON) ?: ""
                val snapshot = try {
                    EasyTierStatusParser.Snapshot.fromJsonString(json)
                } catch (_: Throwable) {
                    EasyTierStatusParser.Snapshot(available = true, error = "解析 EasyTier IPC 响应失败")
                }
                updateCache(snapshot)
                pendingCallbacks.remove(reqId)?.invoke(snapshot)
            }
        },
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bindingInProgress = false
            serviceMessenger = Messenger(service)
            flushQueue()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingInProgress = false
            serviceMessenger = null
            cachedConnected = false
            failAllPending(buildDisconnectDiagnostic("EasyTier 后台进程已断开"))
        }

        override fun onBindingDied(name: ComponentName?) {
            bindingInProgress = false
            serviceMessenger = null
            cachedConnected = false
            failAllPending(buildDisconnectDiagnostic("EasyTier 后台进程意外退出"))
        }
    }

    /**
     * Checks whether BOTH `libeasytier_ffi.so` and `libeasytier_android_jni.so`
     * are packaged in this APK WITHOUT loading them into the Flutter UI process.
     */
    fun isPackaged(context: Context): Boolean {
        return try {
            val nativeDir = context.applicationInfo.nativeLibraryDir
            if (!nativeDir.isNullOrEmpty() &&
                File(nativeDir, "libeasytier_ffi.so").exists() &&
                File(nativeDir, "libeasytier_android_jni.so").exists()
            ) {
                return true
            }
            val cl = LuluEasyTierIpcClient::class.java.classLoader
            if (cl is BaseDexClassLoader) {
                cl.findLibrary("easytier_ffi") != null &&
                    cl.findLibrary("easytier_android_jni") != null
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isConnectedCached(): Boolean = cachedConnected && cachedSelfIp.isNotEmpty()

    fun selfIpCached(): String = cachedSelfIp

    fun status(context: Context, callback: (Map<String, Any?>) -> Unit) {
        if (!isPackaged(context)) {
            callback(
                EasyTierStatusParser.Snapshot(
                    available = false,
                    running = false,
                    vpnActive = false,
                ).toMap(),
            )
            return
        }
        if (serviceMessenger == null && !bindingInProgress && !cachedConnected) {
            callback(
                EasyTierStatusParser.Snapshot(
                    available = true,
                    running = false,
                    vpnActive = false,
                ).toMap(),
            )
            return
        }
        sendRequest(context, MSG_STATUS, Bundle(), callback)
    }

    fun connect(
        context: Context,
        networkName: String,
        networkSecret: String,
        hostname: String,
        customPeers: List<String>,
        callback: (Map<String, Any?>) -> Unit,
    ) {
        val data = Bundle().apply {
            putString(KEY_NETWORK_NAME, networkName)
            putString(KEY_NETWORK_SECRET, networkSecret)
            putString(KEY_HOSTNAME, hostname)
            putStringArrayList(KEY_CUSTOM_PEERS, ArrayList(customPeers))
        }
        sendRequest(context, MSG_CONNECT, data, callback)
    }

    fun disconnect(context: Context, callback: (Map<String, Any?>) -> Unit) {
        if (serviceMessenger == null && !cachedConnected) {
            callback(
                EasyTierStatusParser.Snapshot(
                    available = isPackaged(context),
                    running = false,
                    vpnActive = false,
                ).toMap(),
            )
            return
        }
        sendRequest(context, MSG_DISCONNECT, Bundle(), callback)
    }

    private fun sendRequest(
        context: Context,
        what: Int,
        data: Bundle,
        callback: (Map<String, Any?>) -> Unit,
    ) {
        appContextRef = context.applicationContext
        if (what == MSG_CONNECT) {
            try {
                File(context.applicationContext.filesDir, "easytier_last_crash.txt").delete()
            } catch (_: Throwable) {
            }
        }
        if (!isPackaged(context)) {
            callback(
                EasyTierStatusParser.Snapshot(
                    available = false,
                    running = false,
                    vpnActive = false,
                    error = "当前安装包未内置 EasyTier 组网内核。",
                ).toMap(),
            )
            return
        }

        val reqId = nextReqId.getAndIncrement()
        data.putInt(KEY_REQ_ID, reqId)

        val wrapped: (EasyTierStatusParser.Snapshot) -> Unit = { snap ->
            mainHandler.post { callback(snap.toMap()) }
        }
        pendingCallbacks[reqId] = wrapped

        mainHandler.postDelayed({
            pendingCallbacks.remove(reqId)?.invoke(
                EasyTierStatusParser.Snapshot(
                    available = true,
                    running = cachedConnected,
                    vpnActive = cachedConnected,
                    selfIp = cachedSelfIp,
                    error = "等待 EasyTier 后台响应超时，请稍后重试。",
                ),
            )
        }, IPC_TIMEOUT_MS)

        mainHandler.post {
            val messenger = serviceMessenger
            if (messenger != null) {
                if (!deliver(messenger, what, data, reqId)) {
                    serviceMessenger = null
                    ensureBound(context.applicationContext, PendingSend(what, data, reqId))
                }
            } else {
                ensureBound(context.applicationContext, PendingSend(what, data, reqId))
            }
        }
    }

    private fun ensureBound(appContext: Context, queued: PendingSend) {
        synchronized(queuedRequests) {
            queuedRequests.add(queued)
        }
        if (bindingInProgress) return
        bindingInProgress = true
        val intent = Intent(appContext, LuluEasyTierVpnService::class.java).apply {
            action = LuluEasyTierVpnService.ACTION_BIND_CONTROL
        }
        val ok = try {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            bindingInProgress = false
            failAllPending("无法启动 EasyTier 组网服务进程。")
        }
    }

    private fun flushQueue() {
        val messenger = serviceMessenger ?: return
        val copy: List<PendingSend>
        synchronized(queuedRequests) {
            copy = queuedRequests.toList()
            queuedRequests.clear()
        }
        for (item in copy) {
            if (!deliver(messenger, item.what, item.data, item.reqId)) {
                pendingCallbacks.remove(item.reqId)?.invoke(
                    EasyTierStatusParser.Snapshot(
                        available = true,
                        running = false,
                        error = "发送控制消息到 EasyTier 进程失败。",
                    ),
                )
            }
        }
    }

    private fun deliver(messenger: Messenger, what: Int, data: Bundle, reqId: Int): Boolean {
        return try {
            val msg = Message.obtain(null, what, reqId, 0).apply {
                this.data = data
                replyTo = replyMessenger
            }
            messenger.send(msg)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateCache(snapshot: EasyTierStatusParser.Snapshot) {
        cachedSelfIp = snapshot.selfIp
        cachedConnected = snapshot.running && snapshot.vpnActive && snapshot.selfIp.isNotEmpty()
    }

    private fun buildDisconnectDiagnostic(prefix: String): String {
        val ctx = appContextRef ?: return "$prefix，请重试。"
        val details = mutableListOf<String>()
        try {
            val crashFile = File(ctx.filesDir, "easytier_last_crash.txt")
            if (crashFile.exists()) {
                val text = crashFile.readText(Charsets.UTF_8).trim()
                if (text.isNotEmpty()) {
                    details.add("Java异常: ${text.lines().take(3).joinToString(" | ").take(260)}")
                }
            }
        } catch (_: Throwable) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val am = ctx.getSystemService(ActivityManager::class.java)
                val reasons = am?.getHistoricalProcessExitReasons(ctx.packageName, 0, 8)
                val exitInfo = reasons?.firstOrNull { it.processName.endsWith(":easytier") }
                if (exitInfo != null) {
                    val reasonName = when (exitInfo.reason) {
                        ApplicationExitInfo.REASON_CRASH -> "CRASH"
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                        ApplicationExitInfo.REASON_ANR -> "ANR"
                        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                        else -> "CODE_${exitInfo.reason}"
                    }
                    val desc = (exitInfo.description ?: "").trim().take(200)
                    details.add("系统退出: $reasonName(status=${exitInfo.status})${if (desc.isNotEmpty()) " $desc" else ""}")
                }
            } catch (_: Throwable) {
            }
        }
        return if (details.isEmpty()) {
            "$prefix，请重试。"
        } else {
            "$prefix（${details.joinToString("；")}）"
        }
    }

    private fun failAllPending(error: String) {
        synchronized(queuedRequests) {
            queuedRequests.clear()
        }
        val available = appContextRef?.let { isPackaged(it) } ?: false
        val snap = EasyTierStatusParser.Snapshot(
            available = available,
            running = false,
            vpnActive = false,
            error = error,
        )
        val keys = pendingCallbacks.keys.toList()
        for (key in keys) {
            pendingCallbacks.remove(key)?.invoke(snap)
        }
    }
}
