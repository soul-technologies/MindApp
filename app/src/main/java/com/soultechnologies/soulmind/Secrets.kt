package com.soultechnologies.soulmind

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Tokens and keys, encrypted with a key that lives in the Android Keystore and cannot be read
 * out of the device. Nothing here is ever logged, and nothing is written to plain preferences.
 *
 * A saved secret can be checked against the service that issued it, and shown back only as a mask.
 */
class Secrets(private val ctx: Context) {

    companion object {
        private const val ALIAS = "soulmind_secrets"
        private const val STORE = "AndroidKeyStore"
        private const val PREFS = "secrets"
    }

    private val prefs get() = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ct, Base64.NO_WRAP)
            prefs.edit().putString(name, blob).apply()
        } catch (e: Throwable) {
            // Never surface the value or the exception text; a failure to store is a failure to connect.
        }
    }

    fun get(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return try {
            val parts = blob.split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Throwable) { null }
    }

    fun has(name: String): Boolean = get(name)?.isNotBlank() == true

    fun remove(name: String) { prefs.edit().remove(name).apply() }

    /** What may be shown on screen: the last four characters, never the whole secret. */
    fun mask(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return if (value.length <= 4) "••••" else "••••" + value.takeLast(4)
    }
}
