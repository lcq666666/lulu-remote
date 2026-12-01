// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency PCM audio renderer consuming Opus frames decoded in JNI.
 */
class LowLatencyAudioRenderer {
    companion object {
        private const val TAG = "LuluAudioRenderer"
    }

    private val lock = Any()
    private var track: AudioTrack? = null
    private val muted = AtomicBoolean(false)

    fun isMuted(): Boolean = muted.get()

    fun setMuted(value: Boolean) {
        muted.set(value)
        synchronized(lock) {
            val active = track ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                active.setVolume(if (value) 0f else 1f)
            }
        }
    }

    fun init(sampleRate: Int, channelCount: Int, samplesPerFrame: Int): Int {
        synchronized(lock) {
            releaseLocked()
            val channelMask = when (channelCount) {
                1 -> AudioFormat.CHANNEL_OUT_MONO
                6 -> AudioFormat.CHANNEL_OUT_5POINT1
                else -> AudioFormat.CHANNEL_OUT_STEREO
            }
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                Log.e(TAG, "AudioTrack.getMinBufferSize failed: $minBuffer")
                return -1
            }
            val frameBytes = samplesPerFrame * channelCount * 2
            val bufferSize = maxOf(minBuffer, frameBytes * 4)

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val builder = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }

            return try {
                val created = builder.build()
                if (created.state != AudioTrack.STATE_INITIALIZED) {
                    created.release()
                    -1
                } else {
                    if (muted.get()) created.setVolume(0f)
                    track = created
                    0
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to build AudioTrack", e)
                -1
            }
        }
    }

    fun start() {
        synchronized(lock) {
            try {
                track?.play()
            } catch (_: IllegalStateException) {
            }
        }
    }

    fun play(pcm: ShortArray, sampleCount: Int) {
        if (muted.get() || sampleCount <= 0) return
        val active = synchronized(lock) { track } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                active.write(pcm, 0, sampleCount, AudioTrack.WRITE_NON_BLOCKING)
            } else {
                @Suppress("DEPRECATION")
                active.write(pcm, 0, sampleCount)
            }
        } catch (_: IllegalStateException) {
        }
    }

    fun stop() {
        synchronized(lock) {
            try {
                track?.pause()
                track?.flush()
            } catch (_: IllegalStateException) {
            }
        }
    }

    fun cleanup() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        val old = track
        track = null
        if (old != null) {
            try {
                old.stop()
            } catch (_: IllegalStateException) {
            }
            old.release()
        }
    }
}
