// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.IpPrefix
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.system.OsConstants
import com.lulu.remote.MainActivity
import libtailscale.Libtailscale
import libtailscale.ParcelFileDescriptor
import libtailscale.VPNServiceBuilder
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.InetAddress
import java.util.UUID

/**
 * Android [VpnService] hosting `libtailscale`'s TUN tunnel strictly scoped to
 * LULU Remote (`addAllowedApplication(packageName)`) so domestic apps on the
 * user's phone are completely unaffected while LULU reaches `100.64.x.x` hosts.
 */
class LuluMeshVpnService : VpnService(), libtailscale.IPNService {

    companion object {
        const val ACTION_START_VPN = "com.lulu.remote.mesh.START_VPN"
        const val ACTION_STOP_VPN = "com.lulu.remote.mesh.STOP_VPN"
        const val ACTION_BIND_CONTROL = "com.lulu.remote.mesh.BIND_CONTROL"
        private const val CHANNEL_ID = "lulu_mesh_vpn"
        private const val NOTIFICATION_ID = 47996
    }

    private val instanceId: String = UUID.randomUUID().toString()
    @Volatile
    private var closed = false

    private val controlMessenger: Messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    val replyTo = msg.replyTo ?: return
                    val reqId = msg.arg1
                    val data = msg.data ?: Bundle()
                    val sendReply: (LuluMeshStatusParser.MeshSnapshot) -> Unit = { snap ->
                        try {
                            val reply = Message.obtain(null, LuluMeshIpcClient.MSG_REPLY, reqId, 0).apply {
                                this.data = Bundle().apply {
                                    putString(LuluMeshIpcClient.KEY_SNAPSHOT_JSON, snap.toJsonString())
                                }
                            }
                            replyTo.send(reply)
                        } catch (_: Throwable) {
                            // Caller may have unbound.
                        }
                    }
                    when (msg.what) {
                        LuluMeshIpcClient.MSG_STATUS -> {
                            LuluMeshManager.fetchSnapshotAsync(applicationContext, sendReply)
                        }
                        LuluMeshIpcClient.MSG_CONNECT -> {
                            val controlUrl = data.getString(LuluMeshIpcClient.KEY_CONTROL_URL) ?: ""
                            val authKey = data.getString(LuluMeshIpcClient.KEY_AUTH_KEY) ?: ""
                            val hostname = data.getString(LuluMeshIpcClient.KEY_HOSTNAME) ?: ""
                            LuluMeshManager.connectSnapshotAsync(
                                applicationContext,
                                controlUrl,
                                authKey,
                                hostname,
                                sendReply,
                            )
                        }
                        LuluMeshIpcClient.MSG_DISCONNECT -> {
                            LuluMeshManager.disconnectSnapshotAsync(applicationContext, sendReply)
                        }
                        LuluMeshIpcClient.MSG_LOGOUT -> {
                            LuluMeshManager.logoutSnapshotAsync(applicationContext, sendReply)
                        }
                    }
                }
            },
        )
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action == ACTION_BIND_CONTROL) {
            return controlMessenger.binder
        }
        return super.onBind(intent)
    }

    override fun id(): String = instanceId

    override fun updateVpnStatus(status: Boolean) {
        LuluMeshManager.onVpnActiveChanged(status)
    }

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        LuluMeshManager.setUnderlyingNetworkListener { network ->
            applyUnderlyingNetwork(network)
        }
    }

    private fun installCrashRecorder() {
        val crashFile = File(applicationContext.filesDir, "mesh_last_crash.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val text = "thread=${thread.name}: ${sw.toString().take(1800)}"
                crashFile.writeText(text, Charsets.UTF_8)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP_VPN -> {
                close()
                START_NOT_STICKY
            }
            ACTION_START_VPN, "android.net.VpnService" -> {
                closed = false
                startForegroundNotification()
                LuluMeshManager.ensureInitialized(applicationContext)
                Libtailscale.requestVPN(this)
                START_STICKY
            }
            else -> START_NOT_STICKY
        }
    }

    override fun newBuilder(): VPNServiceBuilder {
        val builder = Builder()
            .setSession("LULU Remote 内置组网")
            .allowFamily(OsConstants.AF_INET)
            .allowFamily(OsConstants.AF_INET6)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        builder.setConfigureIntent(PendingIntent.getActivity(this, 0, launchIntent, piFlags))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Route ONLY LULU Remote through the embedded tailnet so other apps on the phone
        // keep using their direct Wi-Fi / 5G connection untouched.
        try {
            builder.addAllowedApplication(packageName)
        } catch (_: Throwable) {
            // Fallback to full routing if platform rejects per-app scoping.
        }

        val activeNet = LuluMeshManager.currentUnderlyingNetwork()
        if (activeNet != null) {
            builder.setUnderlyingNetworks(arrayOf(activeNet))
        }

        return LuluVpnServiceBuilder(builder)
    }

    override fun close() {
        if (closed) return
        closed = true
        updateVpnStatus(false)
        try {
            Libtailscale.serviceDisconnect(this)
        } catch (_: Throwable) {
            // Ignore shutdown races.
        }
        stopSelf()
    }

    override fun disconnectVPN() {
        stopSelf()
    }

    override fun onRevoke() {
        LuluMeshManager.onVpnRevoked()
        close()
        super.onRevoke()
    }

    override fun onDestroy() {
        LuluMeshManager.setUnderlyingNetworkListener(null)
        close()
        super.onDestroy()
    }

    private fun applyUnderlyingNetwork(network: Network?) {
        try {
            setUnderlyingNetworks(network?.let { arrayOf(it) } ?: emptyArray())
        } catch (_: Throwable) {
            // Best-effort network rebind.
        }
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "强哥远程内置组网",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "保持内嵌 Tailscale/Headscale 私有组网隧道在线"
                    },
                )
            }
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 1, openIntent, piFlags)

        val stopIntent = Intent(this, LuluMeshVpnService::class.java).apply {
            action = ACTION_STOP_VPN
        }
        val stopPending = PendingIntent.getService(this, 2, stopIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val actionIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel)
        val notification = builder
            .setContentTitle("强哥远程 · 内置组网运行中")
            .setContentText("仅接管强哥远程自身的跨网加密连接")
            .setSmallIcon(android.R.drawable.stat_sys_vp_phone_call)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(
                Notification.Action.Builder(
                    actionIcon,
                    "断开组网",
                    stopPending,
                ).build(),
            )
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            try {
                startForeground(NOTIFICATION_ID, notification)
            } catch (_: Throwable) {
                // Keep VPN process alive even if OEM ROM rejects foreground type.
            }
        }
    }
}

private class LuluVpnServiceBuilder(
    private val builder: VpnService.Builder,
) : VPNServiceBuilder {

    override fun addAddress(addr: String, prefixLen: Int) {
        builder.addAddress(addr, prefixLen)
    }

    override fun addDNSServer(addr: String) {
        builder.addDnsServer(addr)
    }

    override fun addRoute(addr: String, prefixLen: Int) {
        builder.addRoute(addr, prefixLen)
    }

    override fun excludeRoute(addr: String, prefixLen: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val prefix = IpPrefix(InetAddress.getByName(addr), prefixLen)
            builder.excludeRoute(prefix)
        }
    }

    override fun addSearchDomain(domain: String) {
        builder.addSearchDomain(domain)
    }

    override fun establish(): ParcelFileDescriptor? {
        val pfd = builder.establish() ?: return null
        return LuluParcelFileDescriptor(pfd)
    }

    override fun setMTU(mtu: Int) {
        builder.setMtu(mtu)
    }
}

private class LuluParcelFileDescriptor(
    private val pfd: android.os.ParcelFileDescriptor,
) : ParcelFileDescriptor {
    override fun detach(): Int = pfd.detachFd()
}
