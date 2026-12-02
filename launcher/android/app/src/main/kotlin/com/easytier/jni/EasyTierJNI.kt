// SPDX-License-Identifier: GPL-3.0-only
package com.easytier.jni

/**
 * Exact JNI facade matching EasyTier v2.6.4 `easytier-android-jni/src/lib.rs`.
 *
 * Kept in package `com.easytier.jni` and preserved by `proguard-rules.pro`
 * because the compiled Rust symbols export `Java_com_easytier_jni_EasyTierJNI_*`.
 * Native libraries are loaded lazily so checking availability never crashes
 * the Flutter UI process or JVM unit tests.
 */
object EasyTierJNI {

    @Volatile
    private var loaded = false

    @Volatile
    private var loadAttempted = false

    @Volatile
    var lastLoadError: String? = null
        private set

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        if (loadAttempted) return false
        loadAttempted = true
        return try {
            // `libeasytier_android_jni.so` dynamically references symbols exported by
            // `libeasytier_ffi.so` (`collect_network_infos`, `run_network_instance`, etc.),
            // so `easytier_ffi` MUST be loaded first.
            System.loadLibrary("easytier_ffi")
            System.loadLibrary("easytier_android_jni")
            loaded = true
            lastLoadError = null
            true
        } catch (t: Throwable) {
            lastLoadError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    @JvmStatic
    external fun setTunFd(instanceName: String, fd: Int): Int

    @JvmStatic
    external fun parseConfig(config: String): Int

    @JvmStatic
    external fun runNetworkInstance(config: String): Int

    @JvmStatic
    external fun retainNetworkInstance(instanceNames: Array<String>?): Int

    /** Note: EasyTier v2.6.4 Rust JNI takes zero parameters. */
    @JvmStatic
    external fun collectNetworkInfos(): String?

    @JvmStatic
    external fun getLastError(): String?

    @JvmStatic
    fun stopAllInstances(): Int = retainNetworkInstance(null)
}
