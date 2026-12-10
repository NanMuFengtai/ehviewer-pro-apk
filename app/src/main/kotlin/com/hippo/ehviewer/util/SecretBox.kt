package com.hippo.ehviewer.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 AndroidKeyStore 里的 AES-GCM 密钥加密一小段字符串（cookie、token 这类）。
 *
 * 原来禁漫的 cookie 是**明文**落在 `files/jm/auth.json` 的，里面有 `ipb_pass_hash`——
 * 等于半个长期凭证，拿到就能冒充登录。这里把密钥放进系统密钥库（应用卸载即失效、
 * 无法导出），密文才落盘。
 *
 * 格式：`base64(iv[12] + ciphertext + tag[16])`，与哔咔密码那套一致。
 */
object SecretBox {

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun encrypt(alias: String, plain: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
        val packed = cipher.iv + cipher.doFinal(plain.encodeToByteArray())
        Base64.getEncoder().encodeToString(packed)
    }.getOrNull()

    /** 解不开（换机、清过密钥库、旧格式）一律返回 null，由调用方决定退回什么。 */
    fun decrypt(alias: String, encoded: String): String? = runCatching {
        val packed = Base64.getDecoder().decode(encoded)
        if (packed.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES))
        cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES).decodeToString()
    }.getOrNull()

    private fun secretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
