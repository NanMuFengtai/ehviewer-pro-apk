@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.store

import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.__CFDictionary
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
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
 * 类型说明（K/N 上很容易踩）：CF 的指针类型是 `CPointer<__X>`，而 Security/CF 函数要的
 * `CFTypeRef?` 是 `COpaquePointer?`，两者不能隐式转换，**每个跨类型传参都要 `.reinterpret()`**；
 * `SecItemCopyMatching` 的结果变量用 `COpaquePointerVar`（就是 `CFTypeRefVar` 的底层类型）。
 *
 * 内存：`CFStringCreateWithCString` 出来的 CFString 没显式 `CFRelease`——
 * 每条只在一次登录/恢复里创建几个，进程内泄漏几 KB 级；换来的是不踩 CF 所有权
 * （对常量误 `CFBridgingRelease` 会释放系统常量，更危险）。
 */
object Keychain {

    /** 统一的 service 名：带 bundle id 前缀。 */
    private const val SERVICE = "moe.tarsin.ehviewer.picacg"

    fun get(account: String): String? = memScoped {
        val dict = mutableQuery(account)
        CFDictionaryAddValue(dict, kSecReturnData?.reinterpret<Unit>(), kCFBooleanTrue?.reinterpret<Unit>())
        val result = alloc<COpaquePointerVar>()
        val status = SecItemCopyMatching(dict.reinterpret<__CFDictionary>(), result.ptr)
        CFRelease(dict.reinterpret<Unit>())
        if (status != errSecSuccess) return null
        val data = CFBridgingRelease(result.value) as? NSData ?: return null
        data.toByteArray().decodeToString()
    }

    fun put(account: String, value: String): Boolean = memScoped {
        val dict = mutableQuery(account)
        // 先删再加：`SecItemAdd` 遇到已存在的 account 会返回 errSecDuplicateItem，
        // 删了再加比「更新」少一套分支，也更不容易出现半旧半新
        SecItemDelete(dict.reinterpret<__CFDictionary>())
        // NSData 是 Kotlin 对象，要过 CFBridgingRetain 才能当 CFTypeRef 用
        val data = CFBridgingRetain(value.encodeToByteArray().toNSData())
        CFDictionaryAddValue(dict, kSecValueData?.reinterpret<Unit>(), data)
        val status = SecItemAdd(dict.reinterpret<__CFDictionary>(), null)
        CFRelease(dict.reinterpret<Unit>())
        status == errSecSuccess
    }

    fun remove(account: String): Boolean = memScoped {
        val dict = mutableQuery(account)
        val status = SecItemDelete(dict.reinterpret<__CFDictionary>())
        CFRelease(dict.reinterpret<Unit>())
        status == errSecSuccess || status == errSecItemNotFound
    }

    private fun mutableQuery(account: String): CFMutableDictionaryRef {
        val dict = CFDictionaryCreateMutable(
            allocator = null,
            capacity = 4.convert(),
            keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
            valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
        ) ?: error("CFDictionaryCreateMutable 失败")
        CFDictionaryAddValue(dict, kSecClass?.reinterpret<Unit>(), kSecClassGenericPassword?.reinterpret<Unit>())
        CFDictionaryAddValue(dict, kSecAttrService?.reinterpret<Unit>(), cfString(SERVICE)?.reinterpret<Unit>())
        CFDictionaryAddValue(dict, kSecAttrAccount?.reinterpret<Unit>(), cfString(account)?.reinterpret<Unit>())
        return dict
    }

    private fun cfString(value: String): CFStringRef? =
        // K/N 把 const char* 映射成了 String?，直接传 Kotlin 字符串即可（内部会复制）
        CFStringCreateWithCString(null, value, kCFStringEncodingUTF8)

    private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
        NSData.dataWithBytes(pinned.addressOf(0).reinterpret<Unit>(), size.toULong())
    }

    private fun NSData.toByteArray(): ByteArray {
        val count = length.toInt()
        if (count == 0) return ByteArray(0)
        return ByteArray(count).apply {
            usePinned { pinned ->
                memcpy(pinned.addressOf(0).reinterpret<Unit>(), bytes, count.convert())
            }
        }
    }
}
