# iOS 阅读进度与详情页「續讀」

状态：**已做**（2026-12-06，分支 `feat/ios-progress`，基于 main `4dbd737`）。
对齐 Android 在 `4dbd737` 修好的那条（PROGRESS 表 + 详情页「續讀 N」），iOS 用 Prefs 做同一件事。

---

## 1. 摸清之前的现状（为什么要改）

| 源 | 阅读器 | 详情页 | 备注 |
|---|---|---|---|
| E 站 | 有：`progress.EHENTAI.<gid>` | **没有**：按钮永远「开始阅读」 | 其实点进去会接着读，只是按钮不说 |
| nhentai | 有：`progress.NHENTAI.<gid>` | **没有** | 同上 |
| hitomi | 有：`progress.HITOMI.<gid>` | **没有** | 阅读器内部自己记，外部不知道 |
| 绅士漫画 | 有：`progress.HTMANGA.<gid>` | **没有** | 同上 |
| 禁漫 | 有，但 key 用的是**章节 id** | **没有**，而且算的是专辑 id | 多话本会出现「详情说有进度、点进去从第 1 页」的错位 |

三个问题：

1. key 的拼法在阅读器里是 `"progress.${site.name}.$galleryId"`，别的页面要用就得再抄一遍字符串。
2. 详情页拿不到进度，按钮不告诉用户「上次读到哪」。
3. 阅读器返回是回**主列表**（`onBack = { screen = Screen.Main }`），回不到详情，也就看不到按钮变化。

---

## 2. 统一存储：`source/ReadProgress.kt`

`Prefs`（就是 iOS 的一套 key-value，落 `UserDefaults` 层）里：

```
key   = progress.<SITE>.<galleryId>
value = 逻辑页号，0-based
```

- **存逻辑页号，不存屏号**。双页一屏两页、纵向滚动一页一项，存屏号切模式就错位。
  换算交给 `TwoPagePager.pageToScreen` / `screenToFirstPage`（core，和 Android 同一份逻辑）。
- **多话按章节 id**：阅读器拿到的 `galleryId` 就是章节 id（禁漫就是这样），
  详情页必须用同一个 id 算进度，否则第 1 话读到 8 页会让「續讀」指错话。
  将来的 picacg 也照这条（一章一条）。
- `resumePage(site, id, pageCount)` 返回 0-based 的可续读页，**null 表示没有**：
  没存过、存的是第 1 页（0）、或者存的页号已经超过当前页数（站点改版变短了 → 夹到最后一页）。
- `resumeLabel(...)` 给详情页用，输出「續讀 6」（1-based，给人看）。
- `write` / `clear` 一个入口，别处不再拼字符串。

---

## 3. 什么时候读、什么时候写

| 时机 | 行为 |
|---|---|
| 进阅读器 | `startPage = ReadProgress.resumePage(...) ?: 0`，双页再 `pageToScreen` |
| 翻页 | `shownPage` 变化 → 写一次（双页写该屏**第一页**的逻辑页号） |
| 刚进阅读器 | 400ms 内不写：首帧 `currentPage` 还没按 `initialPage` 落位，早写会把进度覆盖成第 1 页（之前踩过） |
| 退出阅读器 | `DisposableEffect.onDispose` 再写一次（带 `rememberUpdatedState` 的最新页号），防止 LaunchedEffect 赶不上销毁 |
| 切后台 | 不单独处理：每次翻页已经落过盘，被系统挂起也不丢 |
| 详情页 | 组合期读一次，有进度 → 按钮变「續讀 N（共 X 页）」；点进去阅读器自己按同一个 key 落位 |

---

## 4. 返回路径：阅读器回详情

以前阅读器返回直接回主列表。现在从详情进阅读器时会记一个 `readerParent`，
返回时回到那个详情页（`Screen.Detail` 是 data class，重建后按钮会按最新进度刷新）。

从冒烟路由直接进阅读器（没有父页面）时，返回照旧回主列表。

---

## 5. 冒烟

`ios-hitomi-smoke.yml` 新增两条：

| 路由 | 做什么 | 看什么 |
|---|---|---|
| `hitomi-resume` | 预置第 6 页（0-based 5）→ 打开 4380650 详情并滚到底 | 按钮是「續讀 6（共 18 页）」 |
| `hitomi-resume-read` | 同样预置 → 直接进阅读器（强制单页） | 底栏页码 `6/18` |

> 冒烟工作流没有点击/输入能力，所以「点按钮 → 读两页 → 返回 → 按钮变」这一整条只能靠
> `hitomi-resume`（按钮文案）+ `hitomi-resume-read`（落点）两张截图拼起来证明，
> 真机上再点一遍验交互。

**实拍**（`run 47628227989` SUCCESS，产物 `out/progress2/`）：

- `hitomi-resume.png`：4380650 详情底部「**續讀 6（共 18 页）**」（预置的 0-based 5）
- `hitomi-resume-read.png`：同一本直接进阅读器，底栏 **6/18**，正文是第 6 页
- 同轮 `crash.log` 只有启动标记，没有 Kotlin 异常；各路由 `PROCESS_ALIVE_AFTER`

这里踩了一个小坑并修掉：原来「自动滚到底」只在 `related` 非空时才滚，
相关推荐是 8 次详情请求，慢的时候截图早就拍了（第一轮 `run 47625245231` 的
`hitomi-resume.png` 就停在页面顶部，反而是同轮的 `hitomi-related.png` 拍到了按钮）。
现在详情一渲染先滚一次，related 到了再滚一次。

---

## 6. 双端差异

| 项 | Android | iOS |
|---|---|---|
| 存储 | Room `PROGRESS` 表，`(SITE, GID)` 主键 | Prefs，`progress.<SITE>.<gid>` |
| 写入时机 | `autoSaveProgress`（每屏）+ 退出 | 每次翻页 + 退出补写 |
| hitomi 进度 | 需要补 GALLERIES 最小行（外键），会跟着 WebDAV 同步 | 不碰 Room，不参与同步 |
| picacg | 按 (gid, chapter) | iOS 还没有 picacg 界面，暂不适用 |
| 详情页 | 「續讀 N」 | 同（单双页都按逻辑页号） |
| 阅读器返回 | 回详情 | 同（这轮改成回详情） |

**为什么 iOS 不写 Room**：iOS 侧没有 core 的 Room 依赖（那是 Android 的 `core:data`），
为了一个页码把整个数据层搬过来不值当。等做下载（阅读器优先读本地）或跨设备进度时，
再考虑把进度挪进 core 的公共存储。

---

## 7. 只能手测的

1. 点「續讀 N」→ 阅读器是不是正好落在第 N 页（冒烟只验了直接进阅读器的落点）。
2. 读两页 → 返回详情 → 按钮是不是立刻从「开始阅读」变成「續讀 N」。
3. 切后台几秒再回来：阅读位置不丢（本来就每页写，主要是确认没记错页）。
4. E 站 / nhentai / 禁漫各一本同样验一遍（冒烟只覆盖 hitomi）。
5. 禁漫多话本：第 1 话读到第 8 页，进第 2 话应该从第 1 页开始（章节 id 隔离）。
6. 双页模式翻几屏退出重进：应该回到包含该页的那一屏（不是屏号直接当页号）。

## 8. 已知限制

1. **没有「已读/读完」标记**，也没有按时间排序的「最近阅读」——Prefs 只存页码。
2. **页数变少时夹到最后一页**，不会提示；这只会发生在站点改版。
3. **禁漫多话本只认第一话**：详情页的「开始阅读/續讀」固定取 `series.first()` 的章节 id，
   点下去也是进第一话；章节列表（选第几话）iOS 还没有，属于另一条待办。
