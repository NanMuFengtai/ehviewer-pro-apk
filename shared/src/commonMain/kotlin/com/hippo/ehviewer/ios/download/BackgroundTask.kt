package com.hippo.ehviewer.ios.download

/**
 * 「争取一点后台时间」的包装（iOS 的 `beginBackgroundTask`）。
 *
 * iOS 没有前台服务：App 一退到后台，进程很快被挂起，协程跟着停。挂起不等于失败——
 * 回到前台进程继续跑，下载会接着来。这里只是把系统给的几十秒宽限期用满，
 * 让切出去的那一瞬不至于写一半。
 *
 * **不要**因此在 UI 里承诺「锁屏继续下」：宽限期用完还是会被挂起。
 *
 * 返回的 token 交给 [end]；[begin] 返回 0 表示没拿到（比如已经在后台太久）。
 */
expect object BackgroundTask {
    fun begin(): Long
    fun end(token: Long)
}
