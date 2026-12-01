// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.mesh

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore AES-256-GCM encrypted store backing `libtailscale`'s
 * `EncryptToPref` / `DecryptFromPref` / `GetStateStoreKeysJSON` callbacks.
 *
 * Stored in private `SharedPreferences` (`lulu_tailscale_state`), which is also
 * excluded from cloud backup and device transfer by `@xml/device_data_rules`.
 */
class TailscaleStateCipher(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun encryptToPref(key: String, plaintext: String) {
        if (plaintext.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val encoded = encodeFrame(iv, ciphertext)
        prefs.edit().putString(key, encoded).apply()
    }

    @Synchronized
    fun decryptFromPref(key: String): String {
        val blob = prefs.getString(key, null) ?: return ""
        val frame = decodeFrame(blob) ?: return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(GCM_TAG_BITS, frame.first),
            )
            String(cipher.doFinal(frame.second), Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    @Synchronized
    fun stateStoreKeysJson(): String {
        val array = JSONArray()
        for (rawKey in prefs.all.keys) {
            if (rawKey.startsWith(STATESTORE_PREFIX)) {
                array.put(rawKey.removePrefix(STATESTORE_PREFIX))
            }
        }
        return array.toString()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "lulu_tailscale_state_aes256"
        private const val PREFS_NAME = "lulu_tailscale_state"
        private const val STATESTORE_PREFIX = "statestore-"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        /** Pure framing helper (unit-tested on JVM). */
        fun encodeFrame(iv: ByteArray, ciphertext: ByteArray): String {
            val combined = ByteArray(1 + iv.size + ciphertext.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
            return base64Encode(combined)
        }

        /** Pure framing decoder (unit-tested on JVM). */
        fun decodeFrame(blob: String): Pair<ByteArray, ByteArray>? {
            val raw = base64Decode(blob) ?: return null
            if (raw.size < 2) return null
            val ivLen = raw[0].toInt() and 0xFF
            if (ivLen < 8 || ivLen > 32 || raw.size <= 1 + ivLen) return null
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val ciphertext = raw.copyOfRange(1 + ivLen, raw.size)
            return iv to ciphertext
        }

        private fun base64Encode(bytes: ByteArray): String {
            val androidResult = try {
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            } catch (_: Throwable) {
                null
            }
            if (!androidResult.isNullOrEmpty()) return androidResult
            return java.util.Base64.getEncoder().encodeToString(bytes)
        }

        private fun base64Decode(str: String): ByteArray? {
            if (str.isEmpty()) return null
            val androidResult = try {
                Base64.decode(str, Base64.NO_WRAP)
            } catch (_: Throwable) {
                null
            }
            if (androidResult != null && androidResult.isNotEmpty()) return androidResult
            return try {
                java.util.Base64.getDecoder().decode(str)
            } catch (_: Throwable) {
                null
            }
        }
    }
}
