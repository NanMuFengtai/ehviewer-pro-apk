package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.ios.net.DarwinSourceHttp

/**
 * iOS 侧的源装配。
 *
 * 传输层永远是 [DarwinSourceHttp]；具体的源实现一律由 core 提供，这里只负责
 * 「把 core 的实例塞进 [CoreSources]」，不在这边写任何解析逻辑。
 *
 * 当前状态（2026-12-06）：
 * - core/common 的 `com.ehviewer.core.source` 契约已在 main；
 * - `core/common/.../source/hitomi/HitomiSource.kt` 还在 feat/hitomi-source（渔夫），
 *   没进 main，所以这里暂时装空。合入后把下面那行打开即可，UI 不用改。
 */
object IosSources {
    /** 全 App 复用一个 Ktor Darwin 客户端，复用连接、共用超时。 */
    val http: SourceHttp = DarwinSourceHttp()

    fun install() {
        // 幂等：App() 每次重组都可能调，重复装会覆盖同一个实例，没问题
        installHitomiIfAvailable()
    }

    /**
     * hitomi 的安装点。core 的 HitomiSource 合入后写成一行：
     *
     * ```kotlin
     * CoreSources.install(
     *     HitomiSource(
     *         http = http,
     *         // 域名兜底来自设置项（SettingsScreen 的「hitomi 域名」输入框）
     *         fallbackDomain = { Prefs.getString("hitomi.domain")?.takeIf { it.isNotBlank() } },
     *     ),
     * )
     * ```
     *
     * 依赖方向保持 core → shared 单向：shared 引用 core 的类，core 不认识 iOS。
     */
    private fun installHitomiIfAvailable() {
        if (CoreSources.has(SourceId.HITOMI)) return
        // 接口就绪，实现未合入；见 docs/IOS-HITOMI-DIFF.md §5「待接项」
    }
}
