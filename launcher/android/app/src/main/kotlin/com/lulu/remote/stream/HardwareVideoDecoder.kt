// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-copy hardware video decoder rendering Moonlight Annex-B units directly
 * onto a [Surface].
 */
class HardwareVideoDecoder(
    private val onVideoSize: (width: Int, height: Int) -> Unit,
    private val onFirstFrame: () -> Unit
) {
    companion object {
        private const val TAG = "LuluVideoDecoder"

        fun detectSupportedVideoFormats(codecPreference: String = "auto"): Int {
            val hasHevc = hasHardwareDecoder(MediaFormat.MIMETYPE_VIDEO_HEVC)
            val hasAv1 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                hasHardwareDecoder(MediaFormat.MIMETYPE_VIDEO_AV1)
            return resolveVideoFormatMask(codecPreference, hasHevc, hasAv1)
        }

        /** Pure JVM-testable codec mask resolver matching Sunshine/Moonlight flags. */
        fun resolveVideoFormatMask(
            codecPreference: String,
            hasHevc: Boolean,
            hasAv1: Boolean
        ): Int = when (codecPreference.lowercase()) {
            "h264" -> MoonlightBridge.VIDEO_FORMAT_H264
            "hevc", "h265" -> if (hasHevc) {
                MoonlightBridge.VIDEO_FORMAT_H265 or MoonlightBridge.VIDEO_FORMAT_H264
            } else {
                MoonlightBridge.VIDEO_FORMAT_H264
            }
            "av1" -> if (hasAv1) {
                MoonlightBridge.VIDEO_FORMAT_AV1_MAIN8 or MoonlightBridge.VIDEO_FORMAT_H264
            } else if (hasHevc) {
                MoonlightBridge.VIDEO_FORMAT_H265 or MoonlightBridge.VIDEO_FORMAT_H264
            } else {
                MoonlightBridge.VIDEO_FORMAT_H264
            }
            else -> {
                var mask = MoonlightBridge.VIDEO_FORMAT_H264
                if (hasHevc) mask = mask or MoonlightBridge.VIDEO_FORMAT_H265
                if (hasAv1) mask = mask or MoonlightBridge.VIDEO_FORMAT_AV1_MAIN8
                mask
            }
        }

        private fun hasHardwareDecoder(mime: String): Boolean {
            return try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                list.codecInfos.any { info ->
                    !info.isEncoder &&
                        !isSoftwareOnly(info) &&
                        info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun isSoftwareOnly(info: MediaCodecInfo): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return info.isSoftwareOnly
            }
            val name = info.name.lowercase()
            return name.startsWith("omx.google.") ||
                name.startsWith("c2.android.") ||
                name.contains("sw")
        }

        private fun mimeForFormat(videoFormat: Int): String = when {
            (videoFormat and MoonlightBridge.VIDEO_FORMAT_MASK_AV1) != 0 ->
                MediaFormat.MIMETYPE_VIDEO_AV1
            (videoFormat and MoonlightBridge.VIDEO_FORMAT_MASK_H265) != 0 ->
                MediaFormat.MIMETYPE_VIDEO_HEVC
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }

        fun codecLabelForFormat(videoFormat: Int): String = when {
            (videoFormat and MoonlightBridge.VIDEO_FORMAT_MASK_AV1) != 0 -> "AV1"
            (videoFormat and MoonlightBridge.VIDEO_FORMAT_MASK_H265) != 0 -> "H.265 / HEVC"
            else -> "H.264 / AVC"
        }
    }

    private val lock = Any()
    @Volatile private var surface: Surface? = null
    @Volatile private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val codecActive = AtomicBoolean(false)
    private val firstFrameDelivered = AtomicBoolean(false)

    @Volatile var activeCodecName: String = ""
        private set
    @Volatile var activeCodecLabel: String = "H.264"
        private set
    @Volatile var configuredWidth: Int = 0
        private set
    @Volatile var configuredHeight: Int = 0
        private set

    private var activeVideoFormat: Int = MoonlightBridge.VIDEO_FORMAT_H264
    private var activeRedrawRate: Int = 60

    private val framesRenderedInWindow = AtomicInteger(0)
    private val windowStartMs = AtomicLong(0L)
    @Volatile var currentFps: Int = 0
        private set
    @Volatile var lastDecodeLatencyMs: Double = 0.0
        private set

    fun attachSurface(newSurface: Surface?) {
        var needsIdr = false
        synchronized(lock) {
            surface = newSurface
            if (newSurface == null || !newSurface.isValid) {
                // Android SurfaceHolder.surfaceDestroyed requires all rendering onto the
                // Surface to stop BEFORE returning; releasing MediaCodec here prevents
                // native MediaCodec2 SIGABRT crashes on Xiaomi/Qualcomm HALs on disconnect.
                releaseCodecLocked()
                return
            }
            val currentCodec = codec
            if (currentCodec != null && running.get()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        currentCodec.setOutputSurface(newSurface)
                    } catch (e: Throwable) {
                        Log.w(TAG, "setOutputSurface failed, reconfiguring decoder", e)
                        recreateCodecLocked()
                    }
                    needsIdr = true
                } else {
                    recreateCodecLocked()
                    needsIdr = true
                }
            } else if (currentCodec == null && running.get()) {
                recreateCodecLocked()
                needsIdr = true
            }
        }
        if (needsIdr) {
            MoonlightBridge.nativeRequestIdrFrame()
        }
    }

    fun setup(videoFormat: Int, width: Int, height: Int, redrawRate: Int): Int {
        synchronized(lock) {
            activeVideoFormat = videoFormat
            configuredWidth = width
            configuredHeight = height
            activeRedrawRate = redrawRate.coerceAtLeast(30)
            activeCodecLabel = codecLabelForFormat(videoFormat)
            firstFrameDelivered.set(false)
            windowStartMs.set(SystemClock.elapsedRealtime())
            framesRenderedInWindow.set(0)
            currentFps = 0
        }
        onVideoSize(width, height)
        return 0
    }

    fun start() {
        synchronized(lock) {
            if (running.getAndSet(true)) return
            if (surface != null && surface!!.isValid) {
                recreateCodecLocked()
            }
        }
    }

    fun stop() {
        running.set(false)
        synchronized(lock) {
            releaseCodecLocked()
        }
    }

    fun cleanup() {
        stop()
    }

    fun submitDecodeUnit(
        data: ByteArray,
        length: Int,
        frameType: Int,
        presentationTimeUs: Long
    ): Int {
        if (!running.get()) return MoonlightBridge.DR_OK
        synchronized(lock) {
            if (!running.get()) return MoonlightBridge.DR_OK
            val targetSurface = surface
            if (targetSurface == null || !targetSurface.isValid) {
                return MoonlightBridge.DR_NEED_IDR
            }
            if (codec == null) {
                recreateCodecLocked()
            }
            val active = codec ?: return MoonlightBridge.DR_NEED_IDR
            return try {
                val inputIndex = active.dequeueInputBuffer(2_000)
                if (inputIndex < 0) {
                    return MoonlightBridge.DR_NEED_IDR
                }
                val inputBuffer = active.getInputBuffer(inputIndex)
                    ?: return MoonlightBridge.DR_NEED_IDR
                inputBuffer.clear()
                if (inputBuffer.remaining() < length) {
                    active.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                    return MoonlightBridge.DR_NEED_IDR
                }
                inputBuffer.put(data, 0, length)
                val flags = if (frameType == MoonlightBridge.FRAME_TYPE_IDR) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                val enqueueTimeUs = SystemClock.elapsedRealtimeNanos() / 1000L
                active.queueInputBuffer(inputIndex, 0, length, enqueueTimeUs, flags)
                MoonlightBridge.DR_OK
            } catch (t: Throwable) {
                Log.w(TAG, "Decoder state lost on submit, requesting IDR", t)
                if (running.get() && surface?.isValid == true) {
                    recreateCodecLocked()
                } else {
                    releaseCodecLocked()
                }
                MoonlightBridge.DR_NEED_IDR
            }
        }
    }

    private fun recreateCodecLocked() {
        releaseCodecLocked()
        val targetSurface = surface
        if (targetSurface == null || !targetSurface.isValid || configuredWidth <= 0 || configuredHeight <= 0) {
            return
        }
        val mime = mimeForFormat(activeVideoFormat)
        try {
            val instance = createPreferredDecoder(mime)
            activeCodecName = instance.name
            val format = MediaFormat.createVideoFormat(mime, configuredWidth, configuredHeight)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, activeRedrawRate)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                format.setInteger(MediaFormat.KEY_PRIORITY, 0) // real-time
                format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            }
            instance.configure(format, targetSurface, null, 0)
            instance.start()
            codec = instance
            codecActive.set(true)
            drainThread = Thread({ drainLoop(instance) }, "LuluVideoDrain").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize hardware video decoder for $mime", t)
            releaseCodecLocked()
        }
    }

    private fun createPreferredDecoder(mime: String): MediaCodec {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val hardware = list.codecInfos.firstOrNull { info ->
            !info.isEncoder &&
                !isSoftwareOnly(info) &&
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        return if (hardware != null) {
            MediaCodec.createByCodecName(hardware.name)
        } else {
            MediaCodec.createDecoderByType(mime)
        }
    }

    private fun drainLoop(instance: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running.get() && codecActive.get() && codec === instance) {
            try {
                val outIndex = instance.dequeueOutputBuffer(info, 8_000)
                if (!running.get() || !codecActive.get() || codec !== instance) {
                    if (outIndex >= 0) {
                        try {
                            instance.releaseOutputBuffer(outIndex, false)
                        } catch (_: Throwable) {
                        }
                    }
                    break
                }
                when {
                    outIndex >= 0 -> {
                        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
                        val latencyMs = (nowUs - info.presentationTimeUs) / 1000.0
                        if (latencyMs in 0.0..500.0) {
                            lastDecodeLatencyMs = latencyMs
                        }
                        val render = surface?.isValid == true
                        instance.releaseOutputBuffer(outIndex, render)
                        if (render) recordFrameRendered()
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = instance.outputFormat
                        val w = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        val h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        if (w > 0 && h > 0) {
                            configuredWidth = w
                            configuredHeight = h
                            onVideoSize(w, h)
                        }
                    }
                }
            } catch (_: Throwable) {
                break
            }
        }
    }

    private fun recordFrameRendered() {
        if (firstFrameDelivered.compareAndSet(false, true)) {
            onFirstFrame()
        }
        val count = framesRenderedInWindow.incrementAndGet()
        val now = SystemClock.elapsedRealtime()
        val start = windowStartMs.get()
        val elapsed = now - start
        if (elapsed >= 1000L && windowStartMs.compareAndSet(start, now)) {
            currentFps = ((count * 1000L) / elapsed).toInt()
            framesRenderedInWindow.set(0)
        }
    }

    private fun releaseCodecLocked() {
        // Stop drain loop FIRST and wait for it to exit BEFORE calling codec.stop()/release()
        // so MediaCodec2 HAL never observes concurrent dequeue/render + release.
        codecActive.set(false)
        val oldCodec = codec
        codec = null
        val oldThread = drainThread
        drainThread = null
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            oldThread.interrupt()
            try {
                oldThread.join(450)
            } catch (_: InterruptedException) {
            }
        }
        if (oldCodec != null) {
            try {
                oldCodec.stop()
            } catch (_: Throwable) {
            }
            try {
                oldCodec.release()
            } catch (_: Throwable) {
            }
        }
    }
}
