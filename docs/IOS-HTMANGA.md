# 绅士漫画（wnacg）在 iOS 侧

状态：**已接入**（2026-12-06，分支 `feat/ios-htmanga`，基于 main `1da4e33`）；
收尾批次 `feat/ios-htmanga-polish`（基于 `be6fbc0`，commit `4b8a134`，`run 47621265877` SUCCESS）
补了详情页相关推荐和换源重搜。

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
| 相关推荐 | core 解析了 `relatedIds`，Android 还没接 UI | 详情页底部横向 8 张卡（`IosRelated.loadHtmanga`），点击进同站详情 |
| 换源重搜 | 研究页 chips 里选「漫」，命名空间降级成裸词 | 搜索框旁「换源」→ 选「漫」，同一份映射（core `QueryMapping`） |

---

## 3. 冒烟

`ios-hitomi-smoke.yml` 里和绅士漫画相关的路由（名字沿用 workflow，和 hitomi 无关了）：

| 路由 | 做什么 |
|---|---|
| `htmanga` | 直接进绅士漫画列表（最新） |
| `htmanga-detail` | 先拉最新列表取第一本 → 进它的详情 |
| `htmanga-read` | 同上 → 再拉详情 → 进阅读器第 1 页 |
| `htmanga-related` | 同上 → 进详情后自动滚到最底部，截「相关推荐」那一行 |
| `research-sheet` | H 站搜 `female:sole female` → 弹出「换源重搜」选择框（E/N/H/漫 四个 chip） |
| `research-htmanga` | 把同一个词按 core 的映射切到绅士漫画（降级成 `sole female`），截顶部降级提示 + 结果 |

**本轮实拍**（`run 47621265877` SUCCESS，产物 `out/polish/`）：

- `htmanga-related.png`：62 页本详情底部「相关推荐」8 张卡（横向一行，屏幕里看得到 3 张：
  「さくらんぼ農園」「エロマズン」「浪漫るまん」），来自 8 个 `a.ar_item` 的 id，
  诊断日志里能看到 8 组「详情页 + 图片页」请求（其中 `aid-408708` 的图片页只有 808B，
  没有图，被跳过，所以卡片会少于 8 张）。
- `research-sheet.png`：H 站搜 `female:sole female` 后点「换源」，四个 chip（E/N/H/漫），当前站高亮。
- `research-htmanga.png`：切到「漫」后顶部粉色提示「绅士漫画不支持 female: 语法，已按关键词
  「sole female」搜索」，搜索框是降级后的 `sole female`，结果页出来 1 张卡（wnacg 该词只有 1 本）。

---

## 3.1 换源重搜（iOS 版）

iOS 原来**没有研究页**，所以这一批不是「接一个 chip」，而是补一个最小可用的换源：

- 入口：列表页搜索框展开后、搜索词非空时出现「换源」（空搜索切过去只是「最新」，不是重搜）。
  禁漫不在这套映射里（`Site.toResearchSource() == null`），那页不给入口。
- 选择框：`ui/ResearchSheet.kt`，四个 chip 对应 `ResearchSource`（E / N / H / 漫）。
  点下去先做映射，**映射不了就地显示原因，不关框也不切站**——绝不会「切过去给个空列表」。
- 能搜但有降级（`female:x` → 裸关键词）：关框、切站、把提示交给列表页顶部横幅
  `ResearchNoticeBar`，点「知道了」收掉。
- 映射本体在 **core/common** 的 `com.ehviewer.core.source.search.QueryMapping`（纯函数，18 条单测），
  按 `SourceId` 走。Android 那份在 `app/.../research/QueryMapping.kt`（按 `SiteKey`），规则逐条对齐，
  后续可以删掉 Android 那份直接用 core。

**一个要记住的差异**：iOS 的搜索是「每个列表页自己的状态」，不是独立的研究页，所以换源的效果是
**换站点 + 把同一个词重新发一次搜索**，前进/后退不保留研究记录（Android 有研究页栈）。

---

## 4. 只能手测的

1. **分类浏览**：点 chips 换分类（冒烟只截最新页）。
2. **搜索**：输入关键词（冒烟没有输入能力）。
3. **分页**：滚到底加载下一页。
4. **阅读翻页**：滑动到第 2 页；verify 签名过期后的表现。
5. **域名替换**：设置里换镜像站后列表是否跟着变。
6. **换源**：从搜索页点「换源」→ 选 N（应提示 `female:x` 被降级）→ 再换回 H；
   输入 `language:chinese` 后点「漫」（应就地提示不支持，不切站）。
7. **相关推荐**：点一张卡是否进到那一本的详情；退出重进同一本是否不再发请求（10 分钟缓存）。

---

## 5. 已知限制

1. **verify 过期没有自动重试**。Android 的 `HtmangaPageLoader` 失败时重拉 detail 换新签名；
   iOS 阅读器是按 URL 直接交给 Coil，**没有逐页失败回调**，要做需要先给图片组件加
   `onError`（或补一个 iOS 版的 PageLoader）。签名按天有效：**跨天不关 App 的长会话**
   （后台挂一夜再回阅读器）可能整页 404，退到详情重进即可（会重新拉 detail 拿到新签名）；
   从历史重进也会重拉 detail，等于自然刷新。宁可这样，也不为一天一次的场景改图片组件。
2. **相关推荐一本要 16 次请求**（wnacg 没有列表项接口，每本要「详情页 + 图片页」两次）；
   所以顺序取、单条失败跳过、8 条封顶、按本缓存 10 分钟。慢一点可以接受，不做并发抢请求。
3. **分类列表是 core 里写死的 13 项**（`HtmangaEndpoints.categories`），站点加分类要 core 同步。
4. **无历史/收藏/下载**：和 Android 一致，这批只做浏览 + 阅读。
5. **换源没有研究页栈**：iOS 是「切站 + 重发搜索」，见 §3.1 那条差异。
