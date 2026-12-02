// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-config LAN Sunshine discovery via Android's built-in NsdManager
 * (`_nvstream._tcp.`). When the phone and PC share a Wi-Fi or campus LAN,
 * this discovers the PC's direct IPv4 address automatically so EndpointSelector
 * can bypass Tailscale / Clash TUN completely for 3-10ms latency.
 */
object LanSunshineDiscovery {

    private const val SERVICE_TYPE = "_nvstream._tcp."
    private const val CACHE_TTL_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    private var cachedHosts: List<Map<String, Any>> = emptyList()

    fun discover(
        context: Context,
        timeoutMs: Long = 900L,
        onComplete: (List<Map<String, Any>>) -> Unit
    ) {
        val now = System.currentTimeMillis()
        val cached = cachedHosts
        if (cached.isNotEmpty() && now - cachedAtMs < CACHE_TTL_MS) {
            onComplete(cached)
            return
        }

        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            onComplete(emptyList())
            return
        }

        val finished = AtomicBoolean(false)
        val resolving = AtomicBoolean(false)
        val queue = ConcurrentLinkedQueue<NsdServiceInfo>()
        val results = LinkedHashMap<String, Map<String, Any>>()

        lateinit var discoveryListener: NsdManager.DiscoveryListener

        fun finish() {
            if (!finished.compareAndSet(false, true)) return
            try {
                nsd.stopServiceDiscovery(discoveryListener)
            } catch (_: Throwable) {
            }
            val snapshot = synchronized(results) { results.values.toList() }
            if (snapshot.isNotEmpty()) {
                cachedHosts = snapshot
                cachedAtMs = System.currentTimeMillis()
            }
            mainHandler.post { onComplete(snapshot) }
        }

        fun drainQueue() {
            if (finished.get()) return
            if (!resolving.compareAndSet(false, true)) return
            val next = queue.poll()
            if (next == null) {
                resolving.set(false)
                return
            }
            @Suppress("DEPRECATION")
            try {
                nsd.resolveService(
                    next,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            resolving.set(false)
                            drainQueue()
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            try {
                                @Suppress("DEPRECATION")
                                val host = serviceInfo.host
                                if (host is Inet4Address && !host.isLoopbackAddress && !host.isLinkLocalAddress) {
                                    val ip = host.hostAddress.orEmpty()
                                    val name = serviceInfo.serviceName.orEmpty().trim()
                                    val port = serviceInfo.port.takeIf { it in 1..65535 } ?: 47989
                                    if (ip.isNotEmpty()) {
                                        synchronized(results) {
                                            results[ip] = mapOf(
                                                "name" to name,
                                                "host" to ip,
                                                "port" to port,
                                            )
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                            } finally {
                                resolving.set(false)
                                drainQueue()
                            }
                        }
                    }
                )
            } catch (_: Throwable) {
                resolving.set(false)
                drainQueue()
            }
        }

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = finish()
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (finished.get()) return
                queue.add(serviceInfo)
                drainQueue()
            }
        }

        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            mainHandler.postDelayed({ finish() }, timeoutMs.coerceIn(300L, 2500L))
        } catch (_: Throwable) {
            finish()
        }
    }
}
