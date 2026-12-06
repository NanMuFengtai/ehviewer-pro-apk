package com.ehviewer.core.source.picacg

/**
 * picacg 的邮箱 + 密码存储。
 *
 * 放在 core 是因为 [PicacgSession] 要跨端共用：Android 用 DataStore + AndroidKeyStore，
 * iOS 用 Keychain，两端各自实现这个接口，会话逻辑只写一份。
 *
 * 实现要求：**密码只在本地加密存放，别往日志、UI、同步 payload 里递明文**。
 */
interface PicacgCredentialStore {
    suspend fun email(): String?

    /** 返回明文密码，只给重登用，别往日志/UI 里递。 */
    suspend fun password(): String?

    suspend fun save(email: String, password: String)

    suspend fun clear()

    /** 存过完整的邮箱 + 密码（用来决定冷启动要不要自动恢复会话）。 */
    suspend fun hasCredentials(): Boolean = !email().isNullOrBlank() && !password().isNullOrBlank()
}
