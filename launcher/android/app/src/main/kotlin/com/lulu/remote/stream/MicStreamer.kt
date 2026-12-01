// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures 48 kHz mono voice via Android `AudioRecord` (with hardware AEC/NS
 * when supported), encodes 20ms frames via embedded libopus JNI, and streams
 * `LMIC`-framed packets to the host's authenticated TCP mic ingest port.
 */
class MicStreamer(
    private val hostAddress: String,
    private val ingestPort: Int,
    private val sessionToken: String,
    private val onStopped: (String?) -> Unit
) {
    private val running = AtomicBoolean(false)
    @Volatile var muted: Boolean = false
    @Volatile var pttMode: Boolean = false
    @Volatile var pttPressed: Boolean = false
    @Volatile var latestLevel: Float = 0f
        private set

    private var worker: Thread? = null

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        worker = Thread({ runLoop() }, "LuluMicStreamer").apply { start() }
        return true
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker = null
    }

    @SuppressLint("MissingPermission")
    private fun runLoop() {
        var recorder: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var encoderHandle = 0L
        var socket: Socket? = null
        var failureReason: String? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                MicPacketizer.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                failureReason = "设备不支持 48kHz 麦克风采集"
                return
            }
            val frameBytes = MicPacketizer.FRAME_SAMPLES_20MS * 2
            val bufBytes = maxOf(minBuf, frameBytes * 4)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MicPacketizer.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                failureReason = "无法初始化麦克风录音设备"
                return
            }
            val sessionId = recorder.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
            encoderHandle = MoonlightBridge.nativeMicEncoderCreate(
                MicPacketizer.SAMPLE_RATE_HZ,
                MicPacketizer.CHANNELS,
                32000
            )
            if (encoderHandle == 0L) {
                failureReason = "无法初始化 Opus 语音编码器"
                return
            }

            socket = Socket().apply {
                tcpNoDelay = true
                connect(InetSocketAddress(hostAddress, ingestPort), 4000)
            }
            val out = BufferedOutputStream(socket.getOutputStream(), 4096)
            out.write("AUTH $sessionToken\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()

            val pcm = ShortArray(MicPacketizer.FRAME_SAMPLES_20MS)
            val opusBuf = ByteArray(1024)
            var seq = 0
            val startedAt = SystemClock.elapsedRealtime()
            recorder.startRecording()

            while (running.get()) {
                val read = recorder.read(pcm, 0, pcm.size)
                if (read <= 0) continue
                latestLevel = MicPacketizer.computeNormalizedRms(pcm, read)
                if (!MicPacketizer.shouldTransmit(muted, pttMode, pttPressed)) {
                    continue
                }
                if (read < pcm.size) {
                    pcm.fill(0, read, pcm.size)
                }
                val encodedLen = MoonlightBridge.nativeMicEncoderEncode(
                    encoderHandle,
                    pcm,
                    pcm.size,
                    opusBuf
                )
                if (encodedLen > 0) {
                    val ts = (SystemClock.elapsedRealtime() - startedAt).toInt()
                    val packet = MicPacketizer.packFrame(seq++, ts, opusBuf, encodedLen)
                    out.write(packet)
                    out.flush()
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                failureReason = "麦克风连接已中断"
            }
        } finally {
            running.set(false)
            latestLevel = 0f
            try {
                recorder?.stop()
            } catch (_: Exception) {
            }
            try {
                aec?.release()
            } catch (_: Exception) {
            }
            try {
                ns?.release()
            } catch (_: Exception) {
            }
            try {
                recorder?.release()
            } catch (_: Exception) {
            }
            if (encoderHandle != 0L) {
                MoonlightBridge.nativeMicEncoderDestroy(encoderHandle)
            }
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            onStopped(failureReason)
        }
    }
}
