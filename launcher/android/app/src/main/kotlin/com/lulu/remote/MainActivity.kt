package com.lulu.remote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import com.lulu.remote.stream.MoonlightBridge
import com.lulu.remote.stream.StreamActivity
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    companion object {
        private const val REQ_BUILTIN_STREAM = 47991
    }

    private val channel = "lulu.remote/launch"
    private var pendingStreamResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "lulu.remote/activation")
            .setMethodCallHandler { call, result ->
                if (call.method == "readAndroidId") {
                    result.success(android.provider.Settings.Secure.getString(
                        contentResolver, android.provider.Settings.Secure.ANDROID_ID))
                } else {
                    result.notImplemented()
                }
            }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getLaunchUrlQueryParameters" -> {
                        val params = try {
                            MoonlightBridge.nativeGetLaunchUrlQueryParameters()
                        } catch (_: Throwable) {
                            ""
                        }
                        result.success(params)
                    }
                    "launchBuiltInStream" -> {
                        if (pendingStreamResult != null) {
                            result.success(mapOf("ok" to false, "error" to "已有远程会话正在运行。"))
                            return@setMethodCallHandler
                        }
                        val intent = Intent(this, StreamActivity::class.java).apply {
                            putExtra(StreamActivity.EXTRA_DEVICE_ID, call.argument<String>("deviceId") ?: "")
                            putExtra(StreamActivity.EXTRA_DEVICE_NAME, call.argument<String>("deviceName") ?: "")
                            putExtra(StreamActivity.EXTRA_ADDRESS, call.argument<String>("address") ?: "")
                            putExtra(StreamActivity.EXTRA_APP_VERSION, call.argument<String>("appVersion") ?: "")
                            putExtra(StreamActivity.EXTRA_GFE_VERSION, call.argument<String>("gfeVersion"))
                            putExtra(StreamActivity.EXTRA_RTSP_URL, call.argument<String>("rtspSessionUrl"))
                            putExtra(StreamActivity.EXTRA_CODEC_SUPPORT, call.argument<Int>("serverCodecModeSupport") ?: 1)
                            putExtra(StreamActivity.EXTRA_WIDTH, call.argument<Int>("width") ?: 1920)
                            putExtra(StreamActivity.EXTRA_HEIGHT, call.argument<Int>("height") ?: 1080)
                            putExtra(StreamActivity.EXTRA_FPS, call.argument<Int>("fps") ?: 60)
                            putExtra(StreamActivity.EXTRA_BITRATE, call.argument<Int>("bitrateKbps") ?: 15000)
                            putExtra(StreamActivity.EXTRA_RI_KEY_HEX, call.argument<String>("riKeyHex") ?: "")
                            putExtra(StreamActivity.EXTRA_RI_KEY_ID, call.argument<Int>("riKeyId") ?: 1)
                            putExtra(StreamActivity.EXTRA_SAVE_PREVIEW, call.argument<Boolean>("savePreview") ?: false)
                            putExtra(StreamActivity.EXTRA_PREVIEW_PATH, call.argument<String>("previewPath"))
                            putExtra(StreamActivity.EXTRA_CODEC_PREFERENCE, call.argument<String>("codecPreference") ?: "auto")
                            putExtra(StreamActivity.EXTRA_QUALITY_PRESET_ID, call.argument<String>("qualityPresetId") ?: "office1080")
                            putExtra(StreamActivity.EXTRA_VIEW_ONLY, call.argument<Boolean>("viewOnly") ?: false)
                            putExtra(StreamActivity.EXTRA_CUSTOM_SHORTCUTS_JSON, call.argument<String>("customShortcutsJson"))
                            putExtra(StreamActivity.EXTRA_UNLOCK_SECRET, call.argument<String>("unlockSecret"))
                            putExtra(StreamActivity.EXTRA_AUTO_UNLOCK, call.argument<Boolean>("autoUnlock") ?: false)
                            putExtra(StreamActivity.EXTRA_HOST_LOCKED, call.argument<Boolean>("hostLocked") ?: false)
                            putExtra(StreamActivity.EXTRA_CAN_LOCK_HOST, call.argument<Boolean>("canLockHost") ?: false)
                            putExtra(StreamActivity.EXTRA_CONTROL_CODE, call.argument<String>("controlCode"))
                        }
                        pendingStreamResult = result
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQ_BUILTIN_STREAM)
                    }
                    "isMoonlightInstalled" -> {
                        result.success(packageManager.getLaunchIntentForPackage("com.limelight") != null)
                    }
                    "androidConnectionApps" -> result.success(mapOf(
                        "moonlight" to (packageManager.getLaunchIntentForPackage("com.limelight") != null),
                        "tailscale" to (packageManager.getLaunchIntentForPackage("com.tailscale.ipn") != null)
                    ))
                    "openMoonlight" -> result.success(
                        openMoonlight(packageManager.getLaunchIntentForPackage("com.limelight"))
                    )
                    "launchShortcut" -> {
                        val uuid = call.argument<String>("uuid") ?: ""
                        val appName = call.argument<String>("appName") ?: ""
                        val appId = call.argument<Int>("appId")
                        result.success(launchShortcut(uuid, appName, appId))
                    }
                    else -> result.notImplemented()
                }
            }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_BUILTIN_STREAM) {
            val callback = pendingStreamResult
            pendingStreamResult = null
            if (callback != null) {
                val error = data?.getStringExtra(StreamActivity.RESULT_EXTRA_ERROR)
                val previewSaved = data?.getBooleanExtra(StreamActivity.RESULT_EXTRA_PREVIEW_SAVED, false) ?: false
                val reconnectPresetId = data?.getStringExtra(StreamActivity.RESULT_EXTRA_RECONNECT_PRESET_ID)
                val reconnectCodec = data?.getStringExtra(StreamActivity.RESULT_EXTRA_RECONNECT_CODEC)
                val lockHostOnExit = data?.getBooleanExtra(StreamActivity.RESULT_EXTRA_LOCK_HOST_ON_EXIT, false) ?: false
                callback.success(
                    mapOf(
                        "ok" to (resultCode == Activity.RESULT_OK && error == null),
                        "error" to error,
                        "previewSaved" to previewSaved,
                        "reconnectPresetId" to reconnectPresetId,
                        "reconnectCodec" to reconnectCodec,
                        "lockHostOnExit" to lockHostOnExit
                    )
                )
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun launchShortcut(uuid: String, appName: String, appId: Int?): Boolean {
        // Moonlight Android v12.2's exported ShortcutTrampoline resolves the
        // host from Moonlight's own database and reads AppId as a String.
        val intent = Intent().apply {
            component = ComponentName("com.limelight", "com.limelight.ShortcutTrampoline")
            putExtra("UUID", uuid)
            putExtra("AppName", appName)
            if (appId != null) putExtra("AppId", appId.toString())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return openMoonlight(intent)
    }

    private fun openMoonlight(intent: Intent?): Boolean {
        if (intent == null) return false
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
