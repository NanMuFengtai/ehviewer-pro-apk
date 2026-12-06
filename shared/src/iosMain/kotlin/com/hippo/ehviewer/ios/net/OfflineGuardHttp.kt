@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.net

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import kotlinx.cinterop.toKString
import platform.posix.getenv

/**
 * 冒烟用的离线开关（**只在模拟器冒烟里生效**，正式包恒为关）。
 *
 * 为什么不用「关模拟器网络」：模拟器的网络跟宿主走，`simctl` 没有单独断网的手段，
 * 断宿主会影响整轮测试。这里直接在 HTTP 层抛错，效果一样：**只要还能出图，就一定是读了本地文件**。
 *
 * 用法：`SIMCTL_CHILD_DSH_SMOKE_OFFLINE=1 xcrun simctl launch ...`
 */
class OfflineGuardHttp(private val delegate: SourceHttp) : SourceHttp {

    private val offline: Boolean = getenv("DSH_SMOKE_OFFLINE")?.toKString() == "1"

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse {
        if (offline) {
            throw SourceException.Network("DSH_SMOKE_OFFLINE=1：拒绝联网 $url")
        }
        return delegate.get(url, headers, range)
    }

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
    ): SourceResponse {
        if (offline) {
            throw SourceException.Network("DSH_SMOKE_OFFLINE=1：拒绝联网 POST $url")
        }
        return delegate.post(url, headers, body)
    }
}
