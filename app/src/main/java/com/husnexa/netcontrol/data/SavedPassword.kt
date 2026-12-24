package com.husnexa.netcontrol.data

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
 * The modem password kept by "Remember password": AES-GCM with a key that stays inside the Android Keystore of this phone.
 * Nothing is written unless the user ticks the box; the app has no backup, so it never leaves the phone.
 */
class SavedPassword(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("modem_login", Context.MODE_PRIVATE)

    val exists: Boolean get() = prefs.contains(FIELD)

    /** The saved password, or null when there is none or this phone can no longer read it (then it is forgotten). */
    fun load(): String? {
        val raw = prefs.getString(FIELD, null) ?: return null
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(MODE)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            String(cipher.doFinal(bytes, IV, bytes.size - IV), Charsets.UTF_8)
        } catch (e: Exception) {
            forget()
            null
        }
    }

    fun save(password: String): Boolean = try {
        val cipher = Cipher.getInstance(MODE)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == IV)
        val bytes = cipher.iv + cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(FIELD, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
    } catch (e: Exception) {
        false
    }

    fun forget() {
        prefs.edit().remove(FIELD).commit()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "modem_password"
        const val MODE = "AES/GCM/NoPadding"
        const val FIELD = "password"
        const val IV = 12
    }
}
