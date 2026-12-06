# 绅士漫画（wnacg）在 iOS 侧

状态：**已接入**（2026-12-06，分支 `feat/ios-htmanga`，基于 main `1da4e33`）。

这个源**没有在 iOS 重写任何解析**：解析和 HTTP 都在 `core/common/.../source/htmanga/`（书虫写的），
iOS 只做三件事——注册源、把列表/详情/阅读器接上现有的契约 UI、加一个可配的域名。

---

## 1. 接法（和 hitomi 同一套）

| 层 | 位置 | 说明 |
|---|---|---|
| 源注册 | `shared/src/iosMain/.../source/IosSources.kt` | `HtmangaSource(http = DarwinSourceHttp, baseUrl = Prefs["htmanga.domain"] ?: DEFAULT_BASE_URL)`；`refreshPlatformSources()` 会重建 |
| 站点 | `shared/.../source/Site.kt` | 新增 `HTMANGA("绅漫")`，胶囊自动变成 E/N/H/禁/漫 五格 |
| 列表 | `ui/SourceListScreen.kt` | 最新 + 分类 chips + 搜索；分类走 core 的 `TAGS` 模式（`HtmangaEndpoints.categories` 直接铺 chips） |
| 详情 | `ui/SourceDetailScreen.kt` | 封面 / 页数 / 分类 / 上传者 / 标签 / 开始阅读（复用 hitomi 那套） |
| 阅读器 | `ui/ReaderScreen.kt` | 直连图片，`SourceImage.headers` 为空（wnacg 没有防盗链） |

**UI 复用率**：因为 iOS 的列表/详情/阅读器是「吃 `Source` 接口」写的，接一个新源基本只改注册和
路由，剩下 **0 行**。这和当初把 hitomi UI 做成契约驱动是同一笔收益。

---

## 2. 和 Android 的差异

| 项 | Android | iOS |
|---|---|---|
| 站点胶囊 | E/N/H/禁/漫 五格 | 同（五格） |
| 列表 | 最新 / 分类 chips / 搜索 | 同；分类 chips 直接读 `HtmangaEndpoints.categories` |
| 详情 | 封面/标题/页数/分类/上传者/标签/开始阅读 | 同（iOS 的通用详情页顺带显示语言、日期，htmanga 那两个字段是空的） |
| 阅读器 | `HtmangaPageLoader` 把整本下到 `cacheDir/htmanga/<id>/`，verify 过期自动重拉 detail 再试 | 直接按 URL 加载（Coil），**没有 verify 过期重试**（见已知限制） |
| 图片头 | 无 Referer | 同（headers 为空） |
| 域名 | 设置里可改 `htmanga_base_url` | 设置里可改（`htmanga.domain`），保存后重建源 |
| 历史/收藏/下载 | 只做了浏览+阅读，未落库 | 同；iOS 的历史只记封面，点击会重新拉 detail（拿到新签名） |
| 相关推荐 | core 解析了 `relatedIds`，Android 还没接 UI | iOS 也还没接（详情页只给 hitomi 拉相关推荐） |

---

## 3. 冒烟

`ios-hitomi-smoke.yml` 加了三条路由（名字沿用 workflow，但和 hitomi 无关了）：

| 路由 | 做什么 |
|---|---|
| `htmanga` | 直接进绅士漫画列表（最新） |
| `htmanga-detail` | 先拉最新列表取第一本 → 进它的详情 |
| `htmanga-read` | 同上 → 再拉详情 → 进阅读器第 1 页 |

---

## 4. 只能手测的

1. **分类浏览**：点 chips 换分类（冒烟只截最新页）。
2. **搜索**：输入关键词（冒烟没有输入能力）。
3. **分页**：滚到底加载下一页。
4. **阅读翻页**：滑动到第 2 页；verify 签名过期后的表现。
5. **域名替换**：设置里换镜像站后列表是否跟着变。

---

## 5. 已知限制

1. **verify 过期没有自动重试**。Android 的 `HtmangaPageLoader` 失败时重拉 detail 换新签名；
   iOS 阅读器是按 URL 直接交给 Coil，**没有逐页失败回调**，要做需要先给图片组件加
   `onError`（或补一个 iOS 版的 PageLoader）。签名按天有效，会话内极少遇到；
   从历史重进会重新拉 detail，等于自然刷新。
2. **相关推荐没接**：core 的 `relatedIds` 有数据，iOS 详情页目前只给 hitomi 拉。
3. **没有换源重搜**：研究页只认 E/H/N（渔夫那边 Android 也是这轮才加 htmanga）。
4. **分类列表是 core 里写死的 13 项**（`HtmangaEndpoints.categories`），站点加分类要 core 同步。
5. **无历史/收藏/下载**：和 Android 一致，这批只做浏览 + 阅读。
