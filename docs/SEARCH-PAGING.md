# 跨源搜索：去重、超时隔离、分页与滚动性能（2026-12-12 夜）

入口没变：搜索框输完回车 → `SourceResearchScreen`（全部源）。这份文档只讲这轮动的四件事。

## 1. 同源去重（按 `site:id`，保序）

`SourceSearchApi.kt` 里两个纯函数：

```kotlin
fun dedupeSearchItems(items): List<ResearchItem>          // 一页内部去重
fun mergeSearchPage(existing, next): List<ResearchItem>   // 分页合并去重
```

- key 用 `ResearchItem.key` = `"$siteKey:$id"`，和列表卡片、本地标记、点击跳转同一口径。
- 合并时**保留首次出现的位置**：`[eh:1, eh:2] + [eh:2, eh:3] → [eh:1, eh:2, eh:3]`。
- 同一 id 出现在不同源不算重复（`eh:42` 与 `nhentai:42` 是两条，用户要的是「标源」而不是合并书）。
- `SourceListState.apply` 里统一走它：重置走 `dedupeSearchItems`，追加走 `mergeSearchPage`；禁漫那段按 `albumId` 同样处理。

## 2. 单源超时隔离（8 秒）

- `SourceSearchApi` 新增 `timeoutMs = 8000`，`fetchPage` 用 `withTimeout` 包住整个单源请求（E 站连带那一次退避重试一起包，避免卡在重试里无限等）。
- `SourceSearchOutcome` 新增 `timedOut: Boolean`：超时和「请求失败」分开记，页面顶部才能说清是超时。
- `searchAll` 里 `TimeoutCancellationException` 单独接住 → 该源 `error="xx 超时（8s），其它源照常"`，**其它源的结果照常返回**。
- 页面顶部一条红色提示：`vm.timeoutNotice` → 「hitomi 超时，其它源结果照常显示」；不挡列表、不弹窗。
- 分页请求也走同一个 8s：某一页卡住只让那一段停在原地，用户还能滑别段。

## 3. 分页：逐段各自到底各自翻

- `SourceListState` / `JmSearchState` 都有 `page`、`hasMore`；`vm.loadMore(source)` 与 `vm.loadMoreJm()` 各自独立，互不阻塞。
- 聚合页按「最后可见 index 落在哪一段」决定翻哪一段（段占用 = 段头 1 + 条数 + 加载指示 1）。
- **加载中不清空已有结果**：`apply(reset=false)` 是追加合并，不是替换。
- 同一页只请求一次：`loading` + `hasMore` + `page` 三重闸门；日志里 `page N loaded` 每个 N 只出现一次。

### 一处和原要求的偏差（要码匠确认）

用户最初的字面要求是「滚到底自动加载下一页」。直接做会有一个死结：**段是竖着堆的，第一段（nhentai）会无限延长，后面的 hitomi / 禁漫永远滚不到**——
我在设备上就撞到了：连滚 100 多次还在 nhentai 里。

所以加了每段自动翻页上限 `AUTO_PAGE_LIMIT = 75`（约 3 页）：

- 到上限前：滚到段底自动翻；
- 到上限后：段尾显示「继续加载 xx（已 75 条）」，点了才翻；
- 这样既满足「自动加载」，又保证六段都能滚到。

如果码匠要严格「无限自动滚」，得换布局（比如每段横向 pager / 只显示单源），否则后面几段就是不可达。

## 4. 滚动性能

- 一次搜索只打一轮首屏请求；翻页按段触发，段与段之间不共享 job，不互相等待。
- 离屏卡片不做额外请求（封面走 Coil 缓存），列表 `key` 稳定，滚动不重建卡片状态。
- 实测：`love` 连滚 50+ 条，日志里没有同一页重复请求。

## 5. 验证（emulator-5560，debug 1.0.108+本分支）

用的不是 5554（书虫/质检在用），是我自己起的 5560（AVD `shubook`，软件渲染）。

| 项 | 操作 | 结果 |
| --- | --- | --- |
| 超时隔离 | 搜 `love`，等 hitomi 首屏 8s | 顶部出现「hitomi 超时，其它源结果照常显示」，nhentai / 绅士漫画 / 禁漫 照常出结果；截图 `pg2-3.png` |
| 单源失败 | E 站出口 IP 被封（已知问题） | 段头「E-Hentai 失败 + 重试」，其余段不受影响 |
| 逐段翻页 | 滚到 nhentai 段底 | 日志 `NHENTAI page 1/2/3 loaded`，每页一次 |
| 后续段可达 | 继续下滚 | 经过 绅士漫画 → hitomi（空，超时）→ 哔咔 → 禁漫，都滚得到 |
| 禁漫翻页 | 点「继续加载 禁漫（已 80 条）」 | 日志 `jm page 2 loaded 80 total=1890`，列表追加 |
| 去重 | 单测 6 条覆盖分页重叠 | `mergeSearchPage` 保序去重、跨源同 id 不合并 |

日志证据（`files/logs/hentaiworld-20261212.log`）：

```
18:26:54 NHENTAI page 0 loaded 25 more=true
18:26:56 NHENTAI page 1 loaded 25 more=true
18:26:59 NHENTAI page 2 loaded 25 more=true
18:27:02 W HITOMI page timeout
18:41:04 jm page 1 loaded 80 total=1890
18:41:09 jm page 2 loaded 80 total=1890
```

## 6. 测试

`app/src/test/kotlin/com/hippo/ehviewer/ui/screen/research/SourceSearchApiTest.kt`，13 条（本轮 +6）：

1. 分页重叠去重（`[1,2] + [2,3] = [1,2,3]`，保序）
2. 一页内部去重保序
3. 跨源同 id 不合并
4. 一个源超时不拖累其它源（50ms 超时 vs 500ms 慢 handler）
5. 没超时的源不带 `timedOut` 标记
6. 原有的并发/失败隔离/E 站重试/结果 key 用例

`app` 单测 494 条全绿，`spotlessCheck` 绿，`:app:assembleDebug` 绿。

## 7. 已知限制

1. **只做同源去重**：跨源同一本书不去重（用户要的是标源可见）。
2. **E 站段**本轮仍失败：出口 IP 被封 23h（码匠记过），不是代码问题。
3. **哔咔段**：这台 AVD 没登录，只验证到「未登录时那一段为空/提示」，没有真实结果。
4. 段数固定：五个 `ResearchSource` + 禁漫单独一段；禁漫要做进 `ResearchSource` 得动 core 枚举，iOS 停工期间不碰。
