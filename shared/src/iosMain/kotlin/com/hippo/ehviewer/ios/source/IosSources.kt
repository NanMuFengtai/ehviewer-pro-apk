package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.hitomi.HitomiSource
import com.ehviewer.core.source.htmanga.HtmangaEndpoints
import com.ehviewer.core.source.htmanga.HtmangaSource
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.ios.net.DarwinSourceHttp
import com.hippo.ehviewer.ios.net.DiagLog
import com.hippo.ehviewer.ios.net.LoggingSourceHttp
import com.hippo.ehviewer.ios.net.OfflineGuardHttp
import com.hippo.ehviewer.ios.store.Prefs

/**
 * iOS 侧的源装配。
 *
 * 传输层永远是 [DarwinSourceHttp]；具体的源实现由 core 提供，这里只负责
 * 「把 core 的实例塞进 [CoreSources]」，不在这边写任何解析逻辑。
 *
 * - hitomi（2026-12-06 接入）：`core/common/.../source/hitomi/`
 * - 绅士漫画（2026-12-06 接入）：`core/common/.../source/htmanga/`
 * - picacg（2026-12-07 接入）：`core/common/.../source/picacg/`，
 *   `SourceHttp` 用 Darwin，登录态用 [IosPicacgSession]。
 *   没登录也能构造，`list/detail` 时由 core 抛 `Unauthorized`（登录闸门），
 *   界面上就是「哔咔需要登录」。
 */
object IosSources {
    /**
     * 全 App 复用一个 Ktor Darwin 客户端，复用连接、共用超时。
     *
     * 外面多包一层 [OfflineGuardHttp]：冒烟时设 `DSH_SMOKE_OFFLINE=1` 就拒绝一切联网，
     * 用来证明「页面能出来 = 读的是下载目录里的本地文件」。
     */
    val http: SourceHttp = OfflineGuardHttp(LoggingSourceHttp(DarwinSourceHttp()))

    /** 已装齐三个 core 源？[install] 和 [reinstall] 共用这一个判据。 */
    private fun allInstalled(): Boolean =
        CoreSources.has(SourceId.HITOMI) &&
            CoreSources.has(SourceId.HTMANGA) &&
            CoreSources.has(SourceId.PICACG)

    fun install() {
        // 幂等：App() 每次重组都可能调，已经装过就不再重建（重建会丢掉 core 里的缓存）
        if (allInstalled()) return
        DiagLog.append("[app] start core source install")
        installHitomi()
        installHtmanga()
        installPicacg()
    }

    /**
     * 重建所有源。设置里改了域名/语言之后要调一次，
     * 否则构造时快照进去的兜底域名和默认语言还是旧值。
     */
    fun reinstall() {
        CoreSources.uninstall(SourceId.HITOMI)
        CoreSources.uninstall(SourceId.HTMANGA)
        CoreSources.uninstall(SourceId.PICACG)
        installHitomi()
        installHtmanga()
        installPicacg()
    }

    /** 绅士漫画（wnacg）：HTML 抓取，域名可配（备用镜像），默认用 core 里的主站。 */
    private fun installHtmanga() {
        CoreSources.install(
            HtmangaSource(
                http = http,
                baseUrl = Prefs.getString("htmanga.domain")?.takeIf { it.isNotBlank() }
                    ?: HtmangaEndpoints.DEFAULT_BASE_URL,
            ),
        )
    }

    private fun installHitomi() {
        CoreSources.install(
            HitomiSource(
                http = http,
                // 域名兜底：自动发现失败时用设置里手填的（域名会轮换）
                fallbackDomain = Prefs.getString("hitomi.domain")?.takeIf { it.isNotBlank() },
                defaultLanguage = Prefs.getString("hitomi.language")?.takeIf { it.isNotBlank() } ?: "all",
            ),
        )
    }

    /**
     * picacg：解析/签名/错误码全在 core，iOS 只给 [http] 和登录态。
     * `PicacgFake` 的假数据模式也是 core 的（等渔夫把 Fake 挪进 core 后在这里装），
     * 这里不复制一份。
     */
    private fun installPicacg() {
        CoreSources.install(
            PicacgSource(
                http = http,
                session = IosPicacgSession,
            ),
        )
    }
}
