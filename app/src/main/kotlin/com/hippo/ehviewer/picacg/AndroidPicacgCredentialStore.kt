package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.hippo.ehviewer.Settings

/**
 * 正式实现：和 WebDAV 密码同一套做法（AES-GCM + AndroidKeyStore + base64 落 DataStore）。
 */
object AndroidPicacgCredentialStore : PicacgCredentialStore {

    private const val KEY_ALIAS = "ehviewer.picacg.password"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    override suspend fun email(): String? = Settings.snapshot()[Settings.picacgEmail].takeIf { it.isNotBlank() }

    override suspend fun password(): String? {
        val encoded = Settings.snapshot()[Settings.picacgPasswordCipher] ?: return null
        if (encoded.isEmpty()) return null
        return runCatching {
            val packed = java.util.Base64.getDecoder().decode(encoded)
            if (packed.size <= IV_BYTES) return@runCatching null
            val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
            val spec = javax.crypto.spec.GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey(), spec)
            cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES).decodeToString()
        }.getOrNull()
    }

    override suspend fun save(email: String, password: String) {
        val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(password.encodeToByteArray())
        val packed = cipher.iv + encrypted
        val encoded = java.util.Base64.getEncoder().encodeToString(packed)
        Settings.withMutableSnapshot {
            it[Settings.picacgEmail] = email
            it[Settings.picacgPasswordCipher] = encoded
        }
    }

    override suspend fun clear() {
        Settings.withMutableSnapshot {
            it[Settings.picacgEmail] = ""
            it[Settings.picacgPasswordCipher] = null
        }
    }

    private fun secretKey(): javax.crypto.SecretKey {
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
