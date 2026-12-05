package com.hippo.ehviewer.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hippo.ehviewer.Settings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * WebDAV 密码的落盘方式。
 *
 * 密码**不进** DataStore 明文、不进数据库、不进日志：
 * DataStore 里只放 base64(iv + AES-GCM 密文)，密钥在 AndroidKeyStore 里，导不出来。
 * 换机/卸载会丢密钥（密文变废数据），这是预期行为——重新填一次密码即可。
 */
object SyncSecretStore {
    private const val KEY_ALIAS = "ehviewer.webdav.password"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    suspend fun save(password: String) {
        if (password.isEmpty()) {
            clear()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(password.encodeToByteArray())
        val packed = cipher.iv + encrypted
        val encoded = Base64.encodeToString(packed, Base64.NO_WRAP)
        Settings.withMutableSnapshot { it[Settings.webDavPasswordCipher] = encoded }
    }

    suspend fun load(): String? {
        val encoded = Settings.snapshot()[Settings.webDavPasswordCipher] ?: return null
        if (encoded.isEmpty()) return null
        return runCatching {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            if (packed.size <= IV_BYTES) return@runCatching null
            val iv = packed.copyOfRange(0, IV_BYTES)
            val body = packed.copyOfRange(IV_BYTES, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(body).decodeToString()
        }.getOrNull()
    }

    suspend fun clear() {
        Settings.withMutableSnapshot { it[Settings.webDavPasswordCipher] = null }
    }

    /** 只告诉 UI「存过没有」，不把明文递出去。 */
    suspend fun hasPassword(): Boolean = !Settings.snapshot()[Settings.webDavPasswordCipher].isNullOrEmpty()

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
