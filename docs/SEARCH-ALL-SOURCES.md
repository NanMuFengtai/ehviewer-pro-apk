# 一个搜索框搜全部源（后端能力，2026-12-12）

用户要的是 PicaComic 那种「输完直接搜、不用先挑站」的搜索。页面还在做（码匠那边合并搜索页），
这份文档只讲**后端**：怎么并发取数、失败了怎么办、别的页面怎么复用。

## 1. 单源取一页：`SourceSearchApi`

`app/src/main/kotlin/com/hippo/ehviewer/ui/screen/research/SourceSearchApi.kt`

```kotlin
class SourceSearchApi internal constructor(
    private val handlers: Map<ResearchSource, SourceSearchHandler>,
    ehParallelism: Int = 3,
    private val retryDelayMs: Long = 700L,
) {
    suspend fun fetchPage(source: ResearchSource, mapping: MappedQuery, page: Int, nextUrl: String? = null): SourceSearchPage
    suspend fun searchAll(query: String, origin: ResearchSource, sources: List<ResearchSource> = ResearchSource.entries): List<SourceSearchOutcome>
    companion object { val default: SourceSearchApi }
}
```

- `SourceSearchPage(source, items, hasMore, nextUrl, page)`：一页结果。`nextUrl` 只有 E 站用（它按 URL 翻页），
  其它源按 0 基页号翻。
- `SourceSearchOutcome(source, page?, error?)`：全源搜索里一个源的结局，**page 和 error 二选一**。
  支持不了的查询（`mapping.canSearch == false`）给一页空结果，不当错误——页面要能分开「没搜到」和「搜挂了」。
- 五个 handler（EH / nhentai / hitomi / htmanga / picacg）就是把换源页原来那五段取数原样搬过来，
  解析、分页、文案都没改。**禁漫目前不在 `ResearchSource` 里**，要加得先给 core 的枚举补一项。

## 2. 三条硬规矩

1. **每源一个 job**：`searchAll` 用 `supervisorScope` + `async`，异常在各自 async 内就地转成 `error`，
   一家挂了不影响别家；全挂也不抛给调用方。
2. **E 站限流**：并发的 EH 请求共用 `Semaphore(3)`，超了排队而不是一起打过去；非取消失败退避
   700ms **只重试一次**（509/连接重置够用了，再多用户已经走了）。
3. **不串味**：结果 key 是 `"$siteKey:$id"`（`ResearchItem.key`），两站同 id 也是两条。

## 3. 下拉刷新

搜索栏右上角的刷新按钮全部撤掉，刷新只能靠下拉：

- `ui/tools/RefreshableContent.kt`：`PullToRefreshBox` + 「等加载真的开始」的小状态机。
  为什么要等：hitomi / htmanga / picacg 的 `reload()` 会先清空列表再拉，未登录时还可能直接返回，
  直接拿 `loading` 当 `isRefreshing` 会出现「圈一直转」或者「一拉就没了」。
  现在的做法是：下拉后最多等 800ms 看加载有没有开始，没开始就收起；开始了就等它结束。
- `SearchBarScreen` 新增两个可选参数 `isRefreshing` / `onRefresh`，传了就自动包一层；
  五个列表页（nhentai / hitomi / htmanga / picacg / jm）各自传 `isRefreshing = vm.loading, onRefresh = { vm.reload() }`，
  **没有新造数据通路**。
- E 站列表（`GalleryListScreen` → `ui/main/GalleryList.kt`）本来就有 `pullToRefresh`，没重复包第二层，
  下拉走的是它原来的 `data.refresh()`。

## 4. 测试

`app/src/test/kotlin/com/hippo/ehviewer/ui/screen/research/SourceSearchApiTest.kt`，7 条，全用假 handler、不联网：

1. 五源并发（用「同时在飞的请求数」断言 ≥2，不用墙上时间，CI 上不假红）；
2. 单源抛异常，其余源结果照旧；
3. 全源失败不抛，逐条带错误文案；
4. 同 id 跨源 key 不串味（`eh:42` / `nhentai:42`）；
5. E 站第一次失败后重试一次成功；
6. E 站重试仍失败会抛，且**只重试一次**；
7. 失败源的 `items` 是空表而不是爆炸。

## 5. 已知限制

- **禁漫没进全源搜索**：`ResearchSource` 枚举在 core，加它要动 iOS 共用面，今晚没动。
- **下拉刷新只在列表有滚动容器时最顺手**：空态（未登录/没结果）是一屏居中的 Column，没有可滚区域，
  下拉手势不生效——这时用页面上的「去登录 / 重试」按钮。
- **搜索页本身还没换**：这次只交了后端 + 六页下拉；「输完直接搜、默认全源、结果一页往下看」的页面由码匠接。

## 6. 设备实测（emulator-5560，debug 包 1.0.83-SNAPSHOT）

- 装的是本分支的 debug 包（`com.nmft.hentaiworld.app.debug`），`am start` 冷启动正常。
- **hitomi 页下拉真触发了刷新**：下拉前应用日志最后一条是 `10:07:12 HitomiList: page 0 loaded 25`，
  手势结束后多出一条 `10:07:45 HitomiList: page 0 loaded 25`；过程中的截图能看到列表被清空、只剩加载圈
  （hitomi 的 `reload()` 本来就会先清列表）。
- **E 站与禁漫没验到**：这一版（`7c2692a`）的源标签条点一下就打开搜索页、不是切源，
  横滑又会拉出抽屉，所以稳定导航不到这两页。这是 UI 那边正在改的部分（六站连页滑切），
  不是下拉本身的问题——五个列表页走的是同一套 `SearchBarScreen` 参数。
- 顺带记一条给码匠的现场观察：**点源标签会跳到搜索页，用户会以为「按了就搜」**，
  和「标签 = 切源、搜索走搜索框」的预期冲突，建议在连页滑切落地时一并确认。
