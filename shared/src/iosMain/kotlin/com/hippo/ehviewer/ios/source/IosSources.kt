package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.hitomi.HitomiSource
import com.ehviewer.core.source.htmanga.HtmangaEndpoints
import com.ehviewer.core.source.htmanga.HtmangaSource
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
 * hitomi（2026-12-06 接入）：实现在 `core/common/.../source/hitomi/`，
 * 构造签名 `HitomiSource(http, fallbackDomain: String?, defaultLanguage: String)`。
 */
object IosSources {
    /**
     * 全 App 复用一个 Ktor Darwin 客户端，复用连接、共用超时。
     *
     * 外面多包一层 [OfflineGuardHttp]：冒烟时设 `DSH_SMOKE_OFFLINE=1` 就拒绝一切联网，
     * 用来证明「页面能出来 = 读的是下载目录里的本地文件」。
     */
    val http: SourceHttp = OfflineGuardHttp(LoggingSourceHttp(DarwinSourceHttp()))

    fun install() {
        // 幂等：App() 每次重组都可能调，已经装过就不再重建（重建会丢掉 core 里的缓存）
        if (CoreSources.has(SourceId.HITOMI)) return
        DiagLog.append("[app] start hitomi install")
        installHitomi()
        installHtmanga()
    }

    /**
     * 重建所有源。设置里改了域名/语言之后要调一次，
     * 否则构造时快照进去的兜底域名和默认语言还是旧值。
     */
    fun reinstall() {
        CoreSources.uninstall(SourceId.HITOMI)
        CoreSources.uninstall(SourceId.HTMANGA)
        installHitomi()
        installHtmanga()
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
}
