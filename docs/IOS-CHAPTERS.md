# iOS 多话章节跳转

状态：**已实现**（2026-12-07，分支 `feat/ios-chapters`，基于 main `9dae337`）。
多话的目录/清单规则直接用 core 的 `ChapterLayout` + `pages.json`（`docs/IOS-DOWNLOAD-M1.md` §2.1）。

---

## 1. 做了什么

| 能力 | 实现 |
|---|---|
| 章节行 | 阅读器底栏顶部：`共 N 話` + 每话一个 chip（`1. 第1話 前編`），当前话高亮；点 chip 跳话 |
| 顶栏 | 多话本标题带当前话名：`测试多话本 · 第1話 前編 (3)` |
| 「下一話」 | 翻到**本话最后一屏**且还有下一话时出现（单页/双页都吃这一条） |
| 末屏判定 | **按屏不按页**：双页一屏两页，`lastScreenIndex = screenCount - 1`；和 Android 的 `lastPagerIndex` 同口径 |
| 进度 | 多话本按话分开：`progress.<SITE>.<gid>.c<话号>`；单话本仍是原来的 key（老进度不用迁移） |
| 本地页 | 按话从 `chapterLocalPages(site, gid, chapterIndex)` 取；单话本 `chapterIndex = 0` 等价旧行为 |
| 单话本 | 章节名列表为空 → 底栏不出章节行，其余行为不变 |

章节来源**只有下载目录里的 `pages.json`**（离线可读），阅读器不做任何网络请求。
真正从站点拿章节列表（picacg）要等 iOS 接上那个源。

## 2. 冒烟怎么造多话本

iOS 没有 picacg 源，所以和 Android 一样**用构造目录验**：`download/ChapterFixture.kt`（只给冒烟用）

- 把已下载的 4383139（6 页 webp）拆成两话各 3 页：`<999001-测试多话本>/01-第1話 前編/`、`02-第2話 後編/`
- 每话写一份 `pages.json`（带 `chapterId`），页文件是真实的图片字节（复制），零网络请求
- 登记成「已完成」，所以下载页里也能看到这本

## 3. 冒烟路由与看什么

| 路由 | 做什么 | 看什么 |
|---|---|---|
| `multi-chapter` | 第 1 话第 1 页（单页） | 底栏「共 2 話」+ 第一话 chip 高亮 |
| `multi-chapter-end` | 第 1 话末页（预设进度第 3 页） | 末页出现「下一話」 |
| `multi-chapter-2` | 第 2 话第 1 页 | `1/3`、第二话 chip 高亮（不串页） |
| `multi-chapter-2page` | 双页 + 首页单独一屏，预设第 2 页 | 落在末屏（`[2,3]`）时就有「下一話」→ 证明按屏判边界 |
| `hitomi-read`（回归） | 单话本 | **没有**章节行 |

## 3.1 实跑结果（`run 47679902676` SUCCESS，`ALIVE=34 / GONE=0`）

构造目录落盘确认：`downloads/hitomi/999001-测试多话本/01-第1話 前編`、`02-第2話 後編`，
日志 `[fixture] two chapters -> hitomi/999001-测试多话本 pages=6`。

| 截图 | 结果 |
|---|---|
| `multi-chapter.png` | 顶栏 `测试多话本 · 第1話 前編 (3)`；底栏「共 2 話」+ 第一话 chip 高亮 + `1/3` |
| `multi-chapter-end.png` | 单页 `3/3` 末页 → 章节行右侧出现「下一話」 |
| `multi-chapter-2.png` | `1/3`、第二话 chip 高亮、顶栏 `· 第2話 後編` → 切话不串页 |
| `multi-chapter-2page.png` | 双页模式停在 `2/3`（末屏 `[2,3]`）**也**出现「下一話」→ 按屏判边界成立 |
| `hitomi-reader.png`（回归） | 单话本 1/18，**没有**章节行 |

## 4. 已知限制

1. **章节列表来自下载目录**：没下载的多话本（在线看）暂时没有章节跳转，要等 iOS 接 resort（picacg）后在阅读器里拉章节。
2. **只做「下一話」**，没有「上一話」按钮（可以用章节 chip 回去）。
3. **章节行只在阅读器**：详情页还没有章节列表（Android 的 picacg 详情有）。
4. **进度按话分开**，但详情页的「續讀」还是按整本算（多话本详情页 iOS 还没有）。
5. 构造目录的 id（`999001`）不是真站点 id，只在本机存在。

## 5. 阅读方向与「下一話」的贴边规则（2026-12-07）

Android 手势矩阵发现过一个真冲突：章节浮层固定「上一話在左、下一話在右」，但 **RTL 下
左缘是「下一页」的有效点按区**，第二话首屏点左缘想翻页，结果被浮层吃掉、直接跳回第一话。
修法是抽出纯函数 `chapterHintSide(isPrevious, isRtl)`（现在在 **core** 的
`com.ehviewer.core.reader`，两端共用）：

| 阅读方向 | 上一話 | 下一話 |
| --- | --- | --- |
| LTR | START（左） | END（右） |
| RTL | END（右） | START（左） |

一句话：**浮层只贴「这个方向翻页本来就没页」的那条边。**

### 5.1 iOS 有没有同一个问题

**没有。** iOS 的「下一話」是**底栏章节行里的一个按钮**（`ReaderChrome`），
不在屏幕左右边缘，所以不会和左右缘的点按翻页抢手势。章节 chip 也在底栏。

但这不代表不用管方向：

- core 的 `chapterHintSide` 已经抽出来，iOS 将来如果做边缘浮层（比如仿 Android 的竖条），
  直接用它，不要另写一套 `if (rtl) ... else ...`；
- 点按方向本身由 `TapInvert.HORIZONTAL` 表达（坐标镜像），和浮层位置是两件独立的事。

### 5.2 怎么验「有效方向没被抢」

新增两条冒烟路由，启动后自动点一次边缘（走和手势**完全相同**的
`resolveTapAction` + `turn`，不绕过解析）：

| 路由 | 设置 | 期望 |
| --- | --- | --- |
| `multi-chapter-2-rtl-tap` | 第二话首屏、左右反转（RTL）、点**左缘** | 左缘 = 下一页 → `2/3`，不跳回第一话 |
| `multi-chapter-2-ltr-tap` | 第二话首屏、LTR、点**右缘** | 右缘 = 下一页 → `2/3` |

日志 `[smoke] tap route=… invert=…` + 页面上的提示 `冒烟left缘 → NEXT`。

（`ReaderScreen` 为此加了 `smokeTap: String? = null` 参数，正式包恒为 null。）

### 5.3 实跑结果（run 47727198041，`ALIVE=47 / GONE=0`）

| 截图 | 看到什么 |
| --- | --- |
| `multi-chapter-2-rtl-tap.png` | 第二话首屏点**左缘** → `2/3`；顶栏仍是「第2話 後編」、底栏第 2 话高亮——**没有跳回第一话** |
| `multi-chapter-2-ltr-tap.png` | 第二话首屏点**右缘** → `2/3`（LTR 回归） |

日志：`[smoke] tap route=multi-chapter-2-rtl-tap invert=1`、`[smoke] tap route=multi-chapter-2-ltr-tap invert=0`。

说明：`smokeTap` 在启动 1.5 秒后点，页面提示 2 秒后消失，截图（60 秒）拍不到提示文字，
所以证据看**页码 2/3 + 顶栏章节名 + chip 高亮**这三处；点按走的仍是
`resolveTapAction` + `turn`，没有绕过解析。

### 5.4 两端共用的一份

`chapterHintSide` 现在在 `core/common/.../reader/ChapterHintSide.kt`，单测
`ChapterHintSideTest` 4 条（`core:common:testAndroidHostTest` 本地跑过：4 tests / 0 failures）。

Android 的 `app/.../ui/reader/ReaderPagerBoundary.kt` 里还有一份同签名实现——**建议书虫把那份改成
import core**，别留两份；iOS 这边已经只认 core。
