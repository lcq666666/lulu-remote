// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Main-process IPC client for talking to [LuluMeshVpnService] running inside
 * the isolated `:mesh` process.
 *
 * CRITICAL: This class NEVER loads `libtailscale` or `libgojni.so` inside the
 * Flutter UI process, completely preventing Go runtime signal-handler / thread
 * interference with Flutter (`libflutter.so`) and Dart AOT (`libapp.so`).
 */
object LuluMeshIpcClient {

    const val MSG_STATUS = 1
    const val MSG_CONNECT = 2
    const val MSG_DISCONNECT = 3
    const val MSG_LOGOUT = 4
    const val MSG_REPLY = 100

    const val KEY_REQ_ID = "reqId"
    const val KEY_CONTROL_URL = "controlUrl"
    const val KEY_AUTH_KEY = "authKey"
    const val KEY_HOSTNAME = "hostname"
    const val KEY_SNAPSHOT_JSON = "snapshotJson"

    private const val IPC_TIMEOUT_MS = 25000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val nextReqId = AtomicInteger(1)
    private val pendingCallbacks = ConcurrentHashMap<Int, (LuluMeshStatusParser.MeshSnapshot) -> Unit>()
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

    private val replyMessenger = Messenger(
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what != MSG_REPLY) return
                val reqId = msg.arg1
                val json = msg.data?.getString(KEY_SNAPSHOT_JSON) ?: ""
                val snapshot = LuluMeshStatusParser.fromSnapshotJson(json)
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
            failAllPending("内置组网后台进程已断开，请重试。")
        }

        override fun onBindingDied(name: ComponentName?) {
            bindingInProgress = false
            serviceMessenger = null
            cachedConnected = false
            failAllPending("内置组网后台进程意外退出，请重试。")
        }
    }

    /**
     * Checks whether `libtailscale.aar` is packaged in the APK WITHOUT running
     * `Libtailscale`'s static initializer (`initialize = false`), so `libgojni.so`
     * is NEVER loaded into the Flutter UI process.
     */
    fun isPackaged(): Boolean = try {
        Class.forName(
            "libtailscale.Libtailscale",
            false,
            LuluMeshIpcClient::class.java.classLoader,
        )
        true
    } catch (_: Throwable) {
        false
    }

    fun isConnectedCached(): Boolean = cachedConnected && cachedSelfIp.isNotEmpty()

    fun selfIpCached(): String = cachedSelfIp

    fun status(context: Context, callback: (Map<String, Any?>) -> Unit) {
        if (!isPackaged()) {
            callback(
                LuluMeshStatusParser.MeshSnapshot(
                    available = false,
                    backendState = "Unavailable",
                ).toFlutterMap(),
            )
            return
        }
        // If we haven't connected yet and service isn't bound yet, return fast ready state
        // without even spawning `:mesh` until the user clicks connect or refreshes after connect.
        if (serviceMessenger == null && !bindingInProgress && !cachedConnected) {
            callback(
                LuluMeshStatusParser.MeshSnapshot(
                    available = true,
                    backendState = "Stopped",
                    vpnActive = false,
                ).toFlutterMap(),
            )
            return
        }
        sendRequest(context, MSG_STATUS, Bundle(), callback)
    }

    fun connect(
        context: Context,
        controlUrl: String,
        authKey: String,
        hostname: String,
        callback: (Map<String, Any?>) -> Unit,
    ) {
        val data = Bundle().apply {
            putString(KEY_CONTROL_URL, controlUrl)
            putString(KEY_AUTH_KEY, authKey)
            putString(KEY_HOSTNAME, hostname)
        }
        sendRequest(context, MSG_CONNECT, data, callback)
    }

    fun disconnect(context: Context, callback: (Map<String, Any?>) -> Unit) {
        if (serviceMessenger == null && !cachedConnected) {
            callback(
                LuluMeshStatusParser.MeshSnapshot(
                    available = isPackaged(),
                    backendState = "Stopped",
                    vpnActive = false,
                ).toFlutterMap(),
            )
            return
        }
        sendRequest(context, MSG_DISCONNECT, Bundle(), callback)
    }

    fun logout(context: Context, callback: (Map<String, Any?>) -> Unit) {
        sendRequest(context, MSG_LOGOUT, Bundle(), callback)
    }

    private fun sendRequest(
        context: Context,
        what: Int,
        data: Bundle,
        callback: (Map<String, Any?>) -> Unit,
    ) {
        if (!isPackaged()) {
            callback(
                LuluMeshStatusParser.MeshSnapshot(
                    available = false,
                    backendState = "Unavailable",
                    error = "当前安装包未内置 Tailscale 组网内核。",
                ).toFlutterMap(),
            )
            return
        }

        val reqId = nextReqId.getAndIncrement()
        data.putInt(KEY_REQ_ID, reqId)

        val wrapped: (LuluMeshStatusParser.MeshSnapshot) -> Unit = { snap ->
            mainHandler.post { callback(snap.toFlutterMap()) }
        }
        pendingCallbacks[reqId] = wrapped

        mainHandler.postDelayed({
            pendingCallbacks.remove(reqId)?.invoke(
                LuluMeshStatusParser.MeshSnapshot(
                    available = true,
                    backendState = if (cachedConnected) "Running" else "Stopped",
                    vpnActive = cachedConnected,
                    selfIp = cachedSelfIp,
                    error = "等待内置组网响应超时，请稍后重试。",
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
        val intent = Intent(appContext, LuluMeshVpnService::class.java).apply {
            action = LuluMeshVpnService.ACTION_BIND_CONTROL
        }
        val ok = try {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            bindingInProgress = false
            failAllPending("无法启动内置组网服务进程。")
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
                    LuluMeshStatusParser.MeshSnapshot(
                        available = true,
                        backendState = "Stopped",
                        error = "发送控制消息到内置组网进程失败。",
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

    private fun updateCache(snapshot: LuluMeshStatusParser.MeshSnapshot) {
        cachedSelfIp = snapshot.selfIp
        cachedConnected = snapshot.backendState == "Running" && snapshot.selfIp.isNotEmpty()
    }

    private fun failAllPending(error: String) {
        synchronized(queuedRequests) {
            queuedRequests.clear()
        }
        val snap = LuluMeshStatusParser.MeshSnapshot(
            available = isPackaged(),
            backendState = "Stopped",
            vpnActive = false,
            error = error,
        )
        val keys = pendingCallbacks.keys.toList()
        for (key in keys) {
            pendingCallbacks.remove(key)?.invoke(snap)
        }
    }
}
