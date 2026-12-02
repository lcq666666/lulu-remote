# SPDX-License-Identifier: GPL-3.0-only
# Keep JNI classes, native methods, and callbacks invoked from C (liblulu_stream.so)
# and Go gomobile (libgojni.so / libtailscale.aar) in release builds.

-keepclasseswithmembernames class * {
    native <methods>;
}

# Built-in Moonlight C JNI bridge (lulu_stream_jni.c looks up NativeCallbacks via GetMethodID)
-keep class com.lulu.remote.stream.MoonlightBridge { *; }
-keep class com.lulu.remote.stream.MoonlightBridge$** { *; }

# Built-in Tailscale / Headscale Go gomobile runtime & Kotlin bridges
-keep class go.** { *; }
-keep class libtailscale.** { *; }
-keep class com.lulu.remote.mesh.** { *; }
-dontwarn go.**
-dontwarn libtailscale.**

# Built-in EasyTier v2.6.4 Rust JNI bridge (libeasytier_android_jni.so)
-keep class com.easytier.jni.** { *; }
