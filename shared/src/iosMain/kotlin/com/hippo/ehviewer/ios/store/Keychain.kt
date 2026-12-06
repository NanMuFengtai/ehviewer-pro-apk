@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.store

import kotlinx.cinterop.CFTypeRefVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * 极简 Keychain 封装（`kSecClassGenericPassword`）。
 *
 * 为什么用 Keychain 而不是 NSUserDefaults：picacg 的密码是长期凭据，NSUserDefaults 是
 * 明文 plist（备份、越狱、文件导出都能直接读到）；Keychain 由系统加密、受设备锁保护。
 *
 * service 统一带 bundle id 前缀（`moe.tarsin.ehviewer.picacg`），不与别的 App/模块撞。
 *
 * 实现取舍：这里只做「读/写/删一个 UTF-8 字符串」，不做 sync（iCloud Keychain）、
 * 不做 access group——这个 App 只有一个 target，够用；所以 `kSecAttrAccessible`
 * 用系统默认（设备解锁后可读）。
 *
 * 内存：`CFStringCreateWithCString` 出来的 CFString 没有显式 `CFRelease`——
 * 每条只在一次登录/恢复里创建几个，进程内泄漏几 KB 级，可接受；换来的是代码短、
 * 不踩 K/N 的 CF 所有权（`CFBridgingRelease` 会释放常量，反而更危险）。
 */
object Keychain {

    /** 统一的 service 名：带 bundle id 前缀。 */
    private const val SERVICE = "moe.tarsin.ehviewer.picacg"

    fun get(account: String): String? = memScoped {
        val dict = baseQuery(account)
        CFDictionaryAddValue(dict, kSecReturnData, kCFBooleanTrue)
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(dict, result.ptr)
        CFRelease(dict)
        if (status != errSecSuccess) return null
        val data = CFBridgingRelease(result.value) as? NSData ?: return null
        data.toByteArray().decodeToString()
    }

    fun put(account: String, value: String): Boolean = memScoped {
        val dict = baseQuery(account)
        // 先删再加：`SecItemAdd` 遇到已存在的 account 会返回 errSecDuplicateItem，
        // 删了再加比「更新」少一套分支，也更不容易出现半旧半新
        SecItemDelete(dict)
        val data = value.encodeToByteArray().toNSData()
        CFDictionaryAddValue(dict, kSecValueData, data)
        val status = SecItemAdd(dict, null)
        CFRelease(dict)
        status == errSecSuccess
    }

    fun remove(account: String): Boolean = memScoped {
        val dict = baseQuery(account)
        val status = SecItemDelete(dict)
        CFRelease(dict)
        status == errSecSuccess || status == errSecItemNotFound
    }

    private fun baseQuery(account: String): CFDictionaryRef {
        val dict = CFDictionaryCreateMutable(
            allocator = null,
            capacity = 4.convert(),
            keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
            valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
        ) ?: error("CFDictionaryCreateMutable 失败")
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(dict, kSecAttrService, cfString(SERVICE))
        CFDictionaryAddValue(dict, kSecAttrAccount, cfString(account))
        return dict
    }

    private fun cfString(value: String): CFStringRef? {
        // cstr 必须在 memScoped 里；CFStringCreateWithCString 会复制内容，所以生命周期没问题
        val bytes = value.encodeToByteArray() + byteArrayOf(0)
        return bytes.usePinned { pinned ->
            CFStringCreateWithCString(null, pinned.addressOf(0), kCFStringEncodingUTF8)
        }
    }

    private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
        NSData.dataWithBytes(pinned.addressOf(0), size.toULong())
    }

    private fun NSData.toByteArray(): ByteArray {
        val count = length.toInt()
        if (count == 0) return ByteArray(0)
        return ByteArray(count).apply {
            usePinned { pinned ->
                memcpy(pinned.addressOf(0), bytes, count.convert())
            }
        }
    }
}
