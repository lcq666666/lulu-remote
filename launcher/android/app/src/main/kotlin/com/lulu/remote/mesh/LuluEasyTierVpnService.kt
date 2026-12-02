// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import com.easytier.jni.EasyTierJNI
import com.lulu.remote.MainActivity
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors

/**
 * Isolated `:easytier` [VpnService] hosting embedded EasyTier v2.6.4.
 *
 * Split-tunnel design (zero VPN loop):
 * - Routes ONLY the EasyTier virtual IPv4 subnet (e.g. `10.126.126.0/24`),
 *   scoped strictly to LULU Remote via `addAllowedApplication(packageName)`.
 * - Does NOT hijack `0.0.0.0/0` or system DNS, so EasyTier's own outbound
 *   IPv4/IPv6 P2P/STUN/relay sockets bypass the TUN naturally while other
 *   apps on the phone remain completely untouched.
 * - Keeps the [ParcelFileDescriptor] open for the entire tunnel lifetime
 *   because EasyTier's mobile TUN backend sets `close_fd_on_drop(false)`.
 */
class LuluEasyTierVpnService : VpnService() {

    companion object {
        const val ACTION_KEEP_ALIVE = "com.lulu.remote.easytier.KEEP_ALIVE"
        const val ACTION_STOP_VPN = "com.lulu.remote.easytier.STOP_VPN"
        const val ACTION_BIND_CONTROL = "com.lulu.remote.easytier.BIND_CONTROL"
        private const val CHANNEL_ID = "lulu_easytier_vpn"
        private const val NOTIFICATION_ID = 47997
    }

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lulu-easytier-worker").apply { isDaemon = true }
    }

    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null

    @Volatile
    private var currentNetworkName: String = ""

    @Volatile
    private var currentSelfHostname: String = ""

    private val controlMessenger: Messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    val replyTo = msg.replyTo ?: return
                    val reqId = msg.arg1
                    val data = msg.data ?: Bundle()
                    val sendReply: (EasyTierStatusParser.Snapshot) -> Unit = { snap ->
                        try {
                            val reply = Message.obtain(null, LuluEasyTierIpcClient.MSG_REPLY, reqId, 0).apply {
                                this.data = Bundle().apply {
                                    putString(LuluEasyTierIpcClient.KEY_SNAPSHOT_JSON, snap.toJsonString())
                                }
                            }
                            replyTo.send(reply)
                        } catch (_: Throwable) {
                            // Caller may have unbound.
                        }
                    }
                    when (msg.what) {
                        LuluEasyTierIpcClient.MSG_STATUS -> {
                            worker.execute {
                                sendReply(queryStatusLocked())
                            }
                        }
                        LuluEasyTierIpcClient.MSG_CONNECT -> {
                            val networkName = data.getString(LuluEasyTierIpcClient.KEY_NETWORK_NAME) ?: ""
                            val networkSecret = data.getString(LuluEasyTierIpcClient.KEY_NETWORK_SECRET) ?: ""
                            val hostname = data.getString(LuluEasyTierIpcClient.KEY_HOSTNAME) ?: ""
                            val customPeers = data.getStringArrayList(LuluEasyTierIpcClient.KEY_CUSTOM_PEERS) ?: arrayListOf()
                            worker.execute {
                                sendReply(connectLocked(networkName, networkSecret, hostname, customPeers))
                            }
                        }
                        LuluEasyTierIpcClient.MSG_DISCONNECT -> {
                            worker.execute {
                                sendReply(disconnectLocked())
                            }
                        }
                    }
                }
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action == ACTION_BIND_CONTROL) {
            return controlMessenger.binder
        }
        return super.onBind(intent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP_VPN -> {
                worker.execute { disconnectLocked() }
                START_NOT_STICKY
            }
            ACTION_KEEP_ALIVE, "android.net.VpnService" -> {
                startForegroundNotification(currentNetworkName)
                START_STICKY
            }
            else -> START_NOT_STICKY
        }
    }

    override fun onRevoke() {
        worker.execute { disconnectLocked() }
        super.onRevoke()
    }

    override fun onDestroy() {
        worker.execute { disconnectLocked() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun installCrashRecorder() {
        val crashFile = File(applicationContext.filesDir, "easytier_last_crash.txt")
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

    private fun queryStatusLocked(): EasyTierStatusParser.Snapshot {
        if (!EasyTierJNI.ensureLoaded()) {
            return EasyTierStatusParser.Snapshot(
                available = false,
                running = false,
                vpnActive = false,
                error = EasyTierJNI.lastLoadError ?: "当前安装包未内置 EasyTier 组网内核。",
            )
        }
        val raw = try {
            EasyTierJNI.collectNetworkInfos()
        } catch (t: Throwable) {
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = vpnInterface != null,
                networkName = currentNetworkName,
                error = "读取 EasyTier 状态失败：${t.message}",
            )
        }
        val snap = EasyTierStatusParser.parseNetworkInfosJson(
            rawJson = raw,
            instanceName = EasyTierConfigBuilder.DEFAULT_INSTANCE_NAME,
            vpnActive = vpnInterface != null,
            networkName = currentNetworkName,
        )
        return if (snap.selfHostname.isEmpty() && currentSelfHostname.isNotEmpty()) {
            snap.copy(selfHostname = currentSelfHostname)
        } else {
            snap
        }
    }

    private fun connectLocked(
        networkName: String,
        networkSecret: String,
        hostname: String,
        customPeers: List<String>,
    ): EasyTierStatusParser.Snapshot {
        if (!EasyTierJNI.ensureLoaded()) {
            return EasyTierStatusParser.Snapshot(
                available = false,
                running = false,
                vpnActive = false,
                error = "当前安装包未内置 EasyTier 组网内核：${EasyTierJNI.lastLoadError ?: "native library missing"}",
            )
        }

        val cleanName = networkName.trim()
        if (cleanName.isEmpty()) {
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                error = "请先填写房间名称。",
            )
        }

        val cleanHost = EasyTierConfigBuilder.sanitizeHostname(
            hostname.ifBlank { Build.MODEL ?: "lulu-android" },
        )
        val toml = try {
            EasyTierConfigBuilder.buildToml(
                networkName = cleanName,
                networkSecret = networkSecret,
                hostname = cleanHost,
                customPeers = customPeers,
                instanceName = EasyTierConfigBuilder.DEFAULT_INSTANCE_NAME,
            )
        } catch (t: Throwable) {
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                error = t.message ?: "生成 EasyTier 配置失败。",
            )
        }

        // Validate config before tearing down any existing tunnel.
        // Note: EasyTier Rust JNI throws RuntimeException on error in addition to returning -1.
        val parseErr: String? = try {
            if (EasyTierJNI.parseConfig(toml) != 0) safeLastError() ?: "TOML 配置校验失败" else null
        } catch (t: Throwable) {
            t.message ?: safeLastError() ?: "TOML 配置校验异常"
        }
        if (parseErr != null) {
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = vpnInterface != null,
                networkName = currentNetworkName,
                error = "EasyTier 配置无效：$parseErr",
            )
        }

        // Clean slate before starting the new instance.
        stopInstanceAndTunLocked()
        currentNetworkName = cleanName
        currentSelfHostname = cleanHost

        try {
            val keepAliveIntent = Intent(this, LuluEasyTierVpnService::class.java).apply {
                action = ACTION_KEEP_ALIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(keepAliveIntent)
            } else {
                startService(keepAliveIntent)
            }
        } catch (_: Throwable) {
        }
        startForegroundNotification(cleanName)

        val runErr: String? = try {
            if (EasyTierJNI.runNetworkInstance(toml) != 0) safeLastError() ?: "无法启动 EasyTier 实例" else null
        } catch (t: Throwable) {
            t.message ?: safeLastError() ?: "启动 EasyTier 发生异常"
        }
        if (runErr != null) {
            stopInstanceAndTunLocked()
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                networkName = cleanName,
                error = "启动 EasyTier 失败：$runErr",
            )
        }

        // Wait for EasyTier instance to publish its virtual IPv4 address (typically <1s).
        var latest = queryStatusLocked()
        for (attempt in 0 until 25) {
            if (latest.selfIp.isNotEmpty()) break
            if (!latest.running && !latest.error.isNullOrBlank() && attempt >= 4) break
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                break
            }
            latest = queryStatusLocked()
        }

        if (latest.selfIp.isEmpty()) {
            val errDetail = latest.error ?: safeLastError()
            stopInstanceAndTunLocked()
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                networkName = cleanName,
                error = errDetail ?: "已启动 EasyTier，但未获取到虚拟 IP，请重试。",
            )
        }

        val pfd = establishSplitTunnel(latest.selfIp, latest.prefixLen)
        if (pfd == null) {
            stopInstanceAndTunLocked()
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                networkName = cleanName,
                error = "建立系统 VPN 隧道失败，请重新点击开启并授予 VPN 权限。",
            )
        }

        val tunErr: String? = try {
            val rc = EasyTierJNI.setTunFd(EasyTierConfigBuilder.DEFAULT_INSTANCE_NAME, pfd.fd)
            if (rc != 0) safeLastError() ?: "setTunFd 返回 $rc" else null
        } catch (t: Throwable) {
            t.message ?: safeLastError() ?: "绑定虚拟网卡异常"
        }
        if (tunErr != null) {
            try {
                pfd.close()
            } catch (_: Throwable) {
            }
            stopInstanceAndTunLocked()
            return EasyTierStatusParser.Snapshot(
                available = true,
                running = false,
                vpnActive = false,
                networkName = cleanName,
                error = "绑定虚拟网卡失败：$tunErr",
            )
        }

        vpnInterface = pfd
        startForegroundNotification(cleanName, latest.selfIp)

        // Allow 1 short beat for peer routes to appear after TUN attach.
        try {
            Thread.sleep(400)
        } catch (_: InterruptedException) {
        }
        return queryStatusLocked()
    }

    private fun disconnectLocked(): EasyTierStatusParser.Snapshot {
        stopInstanceAndTunLocked()
        currentNetworkName = ""
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
        return EasyTierStatusParser.Snapshot(
            available = EasyTierJNI.ensureLoaded(),
            running = false,
            vpnActive = false,
        )
    }

    private fun stopInstanceAndTunLocked() {
        try {
            if (EasyTierJNI.ensureLoaded()) {
                EasyTierJNI.stopAllInstances()
            }
        } catch (_: Throwable) {
        }
        val old = vpnInterface
        vpnInterface = null
        if (old != null) {
            try {
                old.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun establishSplitTunnel(selfIp: String, prefixLen: Int): ParcelFileDescriptor? {
        return try {
            val builder = Builder()
                .setSession("强哥远程 · EasyTier 极速组网")
                .setMtu(EasyTierConfigBuilder.DEFAULT_MTU)
                .addAddress(selfIp, prefixLen)
                .allowFamily(OsConstants.AF_INET)
                .allowFamily(OsConstants.AF_INET6)
                .allowBypass()

            val subnetBase = EasyTierStatusParser.subnetBaseIpv4(selfIp, prefixLen)
            if (subnetBase.isNotEmpty()) {
                builder.addRoute(subnetBase, prefixLen)
            }

            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            builder.setConfigureIntent(PendingIntent.getActivity(this, 10, launchIntent, piFlags))

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            // CRITICAL: Do NOT call `addAllowedApplication(packageName)` here!
            // Unlike libtailscale, EasyTier Rust core does NOT call VpnService.protect(fd)
            // on its outbound sockets. On Android 11+ / Xiaomi HyperOS, scoping a subnet-only
            // VPN with addAllowedApplication(packageName) binds this app's UID exclusively
            // to the VPN table (which has no 0.0.0.0/0 or ::/0 default route), blackholing
            // EasyTier's own outbound wss://, STUN, IPv6, and P2P UDP sockets!
            // Because we ONLY route 10.126.0.0/16 (no default route, no DNS hijack),
            // all other apps and all external sockets naturally keep using Wi-Fi / 5G directly.

            builder.establish()
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeLastError(): String? = try {
        EasyTierJNI.getLastError()?.trim()?.ifEmpty { null }
    } catch (_: Throwable) {
        null
    }

    private fun startForegroundNotification(roomName: String, selfIp: String = "") {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "强哥远程 EasyTier 极速组网",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "保持内嵌 EasyTier 国内 P2P / 中继低延迟组网隧道在线"
                    },
                )
            }
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 11, openIntent, piFlags)

        val stopIntent = Intent(this, LuluEasyTierVpnService::class.java).apply {
            action = ACTION_STOP_VPN
        }
        val stopPending = PendingIntent.getService(this, 12, stopIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val actionIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel)
        val subtitle = when {
            selfIp.isNotEmpty() && roomName.isNotEmpty() -> "房间 $roomName · 虚拟 IP $selfIp"
            roomName.isNotEmpty() -> "正在加入房间 $roomName…"
            else -> "仅接管强哥远程自身的虚拟子网流量"
        }
        val notification = builder
            .setContentTitle("强哥远程 · EasyTier 极速组网运行中")
            .setContentText(subtitle)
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
            }
        }
    }
}
