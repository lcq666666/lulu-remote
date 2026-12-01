// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

/**
 * JNI wrapper over moonlight-common-c + libopus (`liblulu_stream.so`).
 * All constants mirror `Limelight.h`.
 */
object MoonlightBridge {
    /** Serializes nativeStartConnection / nativeStopConnection across rapid reconnects. */
    val sessionLock = Any()

    init {
        System.loadLibrary("lulu_stream")
    }

    // Video formats
    const val VIDEO_FORMAT_H264 = 0x00000001
    const val VIDEO_FORMAT_H265 = 0x00000100
    const val VIDEO_FORMAT_AV1_MAIN8 = 0x00001000
    const val VIDEO_FORMAT_MASK_H264 = 0x0000000F
    const val VIDEO_FORMAT_MASK_H265 = 0x00000F00
    const val VIDEO_FORMAT_MASK_AV1 = 0x0000F000

    // Frame & decode status
    const val FRAME_TYPE_PFRAME = 0x00
    const val FRAME_TYPE_IDR = 0x01
    const val DR_OK = 0
    const val DR_NEED_IDR = -1

    // Connection status
    const val CONN_STATUS_OKAY = 0
    const val CONN_STATUS_POOR = 1

    // Mouse buttons
    const val BUTTON_ACTION_PRESS: Byte = 0x07
    const val BUTTON_ACTION_RELEASE: Byte = 0x08
    const val BUTTON_LEFT = 0x01
    const val BUTTON_MIDDLE = 0x02
    const val BUTTON_RIGHT = 0x03
    const val BUTTON_X1 = 0x04
    const val BUTTON_X2 = 0x05

    // Keyboard
    const val KEY_ACTION_DOWN: Byte = 0x03
    const val KEY_ACTION_UP: Byte = 0x04
    const val MODIFIER_SHIFT: Byte = 0x01
    const val MODIFIER_CTRL: Byte = 0x02
    const val MODIFIER_ALT: Byte = 0x04
    const val MODIFIER_META: Byte = 0x08
    const val MODIFIER_EXTENDED: Byte = 0x10
    const val SS_KBE_FLAG_NON_NORMALIZED: Byte = 0x01

    // Native touch & pen
    const val LI_TOUCH_EVENT_HOVER: Byte = 0x00
    const val LI_TOUCH_EVENT_DOWN: Byte = 0x01
    const val LI_TOUCH_EVENT_UP: Byte = 0x02
    const val LI_TOUCH_EVENT_MOVE: Byte = 0x03
    const val LI_TOUCH_EVENT_CANCEL: Byte = 0x04
    const val LI_TOUCH_EVENT_CANCEL_ALL: Byte = 0x07
    const val LI_ROT_UNKNOWN = 0xFFFF
    const val LI_TOOL_TYPE_PEN: Byte = 0x01
    const val LI_TOOL_TYPE_ERASER: Byte = 0x02
    const val LI_TILT_UNKNOWN: Byte = -1 // 0xFF unsigned
    const val LI_FF_PEN_TOUCH_EVENTS = 0x01L

    // Gamepad buttons (Xbox layout)
    const val GP_UP = 0x0001
    const val GP_DOWN = 0x0002
    const val GP_LEFT = 0x0004
    const val GP_RIGHT = 0x0008
    const val GP_PLAY = 0x0010
    const val GP_BACK = 0x0020
    const val GP_LS_CLK = 0x0040
    const val GP_RS_CLK = 0x0080
    const val GP_LB = 0x0100
    const val GP_RB = 0x0200
    const val GP_A = 0x1000
    const val GP_B = 0x2000
    const val GP_X = 0x4000
    const val GP_Y = 0x8000

    interface NativeCallbacks {
        fun onStageStarting(stage: Int, stageName: String)
        fun onStageComplete(stage: Int)
        fun onStageFailed(stage: Int, stageName: String, errorCode: Int)
        fun onConnectionStarted()
        fun onConnectionTerminated(errorCode: Int)
        fun onConnectionStatusUpdate(status: Int)
        fun onVideoSetup(videoFormat: Int, width: Int, height: Int, redrawRate: Int): Int
        fun onVideoStart()
        fun onVideoStop()
        fun onVideoCleanup()
        fun onVideoSubmitDecodeUnit(
            data: ByteArray,
            length: Int,
            frameNumber: Int,
            frameType: Int,
            presentationTimeUs: Long,
            hostProcessingLatencyTenthMs: Int
        ): Int
        fun onAudioInit(sampleRate: Int, channelCount: Int, samplesPerFrame: Int): Int
        fun onAudioStart()
        fun onAudioStop()
        fun onAudioCleanup()
        fun onAudioPlay(pcm: ShortArray, sampleCount: Int)
    }

    data class StreamStats(
        val rttMs: Long,
        val rttVarianceMs: Long,
        val videoPackets: Long,
        val videoFecRecovered: Long,
        val videoFecFailed: Long,
        val audioPackets: Long,
        val hostFeatureFlags: Long
    ) {
        val supportsPenTouch: Boolean get() = (hostFeatureFlags and LI_FF_PEN_TOUCH_EVENTS) != 0L
        val videoLossPercent: Double
            get() = if (videoPackets <= 0) 0.0
            else (videoFecFailed.toDouble() * 100.0 / videoPackets.toDouble()).coerceIn(0.0, 100.0)
    }

    fun getStats(): StreamStats {
        val raw = nativeGetStats()
        if (raw == null || raw.size < 7) {
            return StreamStats(-1, -1, 0, 0, 0, 0, 0)
        }
        return StreamStats(raw[0], raw[1], raw[2], raw[3], raw[4], raw[5], raw[6])
    }

    @JvmStatic external fun nativeGetLaunchUrlQueryParameters(): String
    @JvmStatic external fun nativeStartConnection(
        address: String,
        appVersion: String,
        gfeVersion: String?,
        rtspUrl: String?,
        serverCodecModeSupport: Int,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
        packetSize: Int,
        supportedVideoFormats: Int,
        clientRefreshRateX100: Int,
        riKey: ByteArray,
        riKeyId: Int,
        callbacks: NativeCallbacks
    ): Int
    @JvmStatic external fun nativeStopConnection()
    @JvmStatic external fun nativeInterruptConnection()
    @JvmStatic external fun nativeRequestIdrFrame()
    @JvmStatic external fun nativeGetStats(): LongArray?
    @JvmStatic external fun nativeSendMouseMove(dx: Short, dy: Short): Int
    @JvmStatic external fun nativeSendMousePosition(x: Short, y: Short, refW: Short, refH: Short): Int
    @JvmStatic external fun nativeSendMouseMoveAsPosition(dx: Short, dy: Short, refW: Short, refH: Short): Int
    @JvmStatic external fun nativeSendMouseButton(action: Byte, button: Int): Int
    @JvmStatic external fun nativeSendHighResScroll(amount: Short): Int
    @JvmStatic external fun nativeSendHighResHScroll(amount: Short): Int
    @JvmStatic external fun nativeSendKeyboardEvent2(keyCode: Short, action: Byte, modifiers: Byte, flags: Byte): Int
    @JvmStatic external fun nativeSendUtf8Text(textUtf8: ByteArray): Int
    @JvmStatic external fun nativeSendTouchEvent(
        eventType: Byte,
        pointerId: Int,
        x: Float,
        y: Float,
        pressure: Float,
        major: Float,
        minor: Float,
        rotation: Int
    ): Int
    @JvmStatic external fun nativeSendPenEvent(
        eventType: Byte,
        toolType: Byte,
        penButtons: Byte,
        x: Float,
        y: Float,
        pressure: Float,
        major: Float,
        minor: Float,
        rotation: Int,
        tilt: Byte
    ): Int
    @JvmStatic external fun nativeSendControllerEvent(
        controllerNumber: Int,
        activeMask: Int,
        buttonFlags: Int,
        leftTrigger: Int,
        rightTrigger: Int,
        leftStickX: Short,
        leftStickY: Short,
        rightStickX: Short,
        rightStickY: Short
    ): Int
    @JvmStatic external fun nativeMicEncoderCreate(sampleRate: Int, channels: Int, bitrateBps: Int): Long
    @JvmStatic external fun nativeMicEncoderEncode(handle: Long, pcm: ShortArray, frameSamples: Int, outBuf: ByteArray): Int
    @JvmStatic external fun nativeMicEncoderDestroy(handle: Long)
}
