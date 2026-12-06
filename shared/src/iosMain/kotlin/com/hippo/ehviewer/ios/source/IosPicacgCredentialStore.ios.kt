@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.hippo.ehviewer.ios.store.Keychain

/**
 * Keychain 版凭据存储。
 *
 * 只存邮箱 + 密码两个独立条目（都是 UTF-8 字符串）；token 是会话内的易失值，
 * 不落盘——它由 `PicacgSession` 在内存里持有，过期就用存下的邮箱密码重登。
 *
 * `clear()` 两条一起删；删不存在的条目不报错。
 */
actual object IosPicacgCredentialStore : PicacgCredentialStore {

    private const val KEY_EMAIL = "picacg.email"
    private const val KEY_PASSWORD = "picacg.password"

    override suspend fun email(): String? = Keychain.get(KEY_EMAIL)

    override suspend fun password(): String? = Keychain.get(KEY_PASSWORD)

    override suspend fun save(email: String, password: String) {
        Keychain.put(KEY_EMAIL, email.trim())
        Keychain.put(KEY_PASSWORD, password)
    }

    override suspend fun clear() {
        Keychain.remove(KEY_EMAIL)
        Keychain.remove(KEY_PASSWORD)
    }
}
