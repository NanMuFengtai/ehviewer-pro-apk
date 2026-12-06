package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.picacg.PicacgCredentialStore

/**
 * picacg 的邮箱 + 密码存储（平台实现）。
 *
 * iOS：Keychain（`kSecClassGenericPassword`，service = `moe.tarsin.ehviewer.picacg`）。
 * Android：DataStore + AndroidKeyStore（`AndroidPicacgCredentialStore`）。
 *
 * 接口本身在 core（[PicacgCredentialStore]），会话逻辑（`PicacgSession`）只写一份。
 */
expect object IosPicacgCredentialStore : PicacgCredentialStore
