# iOS：下一话首屏预取

对齐 Android 的 `NextChapterPrefetch`（书虫 `a8038b3`）。目标只有一个：**停在末屏、点「下一話」之后，新话第一屏别再等读盘 + 解码**。

## 1. iOS 原来切话时在等什么

iOS 的阅读页不是 Android 那种 `PageLoader`，一页就是一次组合：

```
LocalPageImage
  └─ LaunchedEffect(path)      FileSystem.SYSTEM.read(...)   ← 读盘（主线程）
  └─ AsyncImage(model = ByteArray)                          ← Coil 解码
```

切话时 `Screen.Reader` 换了 `pages` / `chapterIndex`，新话第一页重新走这两步。文件 0.5–3 MB，读盘 + 解码都在切话那一帧里，用户看到的就是「点了下一話，先黑一下」。

## 2. 做成什么样

| 环节 | iOS 的做法 |
| --- | --- |
| 触发 | 停在末屏（`hasNextChapter` 为真）+ 横向 + 下一话**整话在本地** + 没预取过 |
| 取什么 | 下一话第一屏的逻辑页（单页 `[0]`；双页按 core `TwoPagePager.pagesAt(0)`，iOS 的 coverAlone 恒为 true → 也是 `[0]`） |
| 怎么取 | 读盘 → Skia 解码 + `toComposeImageBitmap()` 拿到 `ImageBitmap` → 存进 `NextChapterPrefetch` 的进程内缓存，**缓存键是文件路径** |
| 切话后 | `LocalPageImage` 先 `take(path)`，命中就直接 `Image(bitmap=...)`，跳过读盘和解码 |
| 取消 | 碰屏（点击解析前）、翻走（离开末屏）、退出阅读器（`onBack`）、下一话不在本地 |

为什么不照 Android 那样只缓存字节：iOS 的 `AsyncImage(model = ByteArray)` 对 ByteArray 没有稳定的内存缓存键，每次组合都会重新解码。缓存**解码结果**才真的省时间，代价是第一屏 1–2 张图的内存，放掉时机很明确。

**只对本地已下载的多话本做**，在线本一页都不碰（判据里 `ONLINE` 那条）。理由和 Android 一样：预取是为省 IO，不是为抢网络。

## 3. 判据放在 core（和 Android 同口径）

`core/common/.../reader/NextChapterPrefetch.kt`：

```kotlin
fun decideNextChapterPrefetch(
    atLastScreen, vertical, enabled, chapterIndex, chapterCount,
    nextChapterLocal, alreadyPrefetched, firstScreenPages,
): PrefetchDecision   // Start(chapterIndex, pages) / Skip(reason)
```

跳过原因是枚举（`不在末屏 / 已是最后一话 / 下一话不在本地 / 纵向 / 预取已关 / 已经预取过 / 没有可预取的页`），**直接进日志**，不用猜「为什么没预取」。

`NextChapterPrefetchTest` 11 条（`core:common` host 测试，本机能跑）：

```
:core:common:testAndroidHostTest   BUILD SUCCESSFUL
```

覆盖：末屏 + 本地 + 有下一话才取、不在末屏、最后一话、单话本、在线本、纵向、关掉开关、已经预取过、第一屏为空、双页第一屏取两页、中间话取下一话。

## 4. 怎么验（同一份构建的前后对照）

iOS 没有 `am instrument` 那种确定性入口（instrumentation 会重启 App 进程，阅读器状态就没了），所以用两条冒烟路由 + 诊断日志：

| 路由 | `prefetchEnabled` | 干什么 |
| --- | --- | --- |
| `multi-chapter-prefetch` | true | 停在第 1 话末页，3 秒后自动切第 2 话 |
| `multi-chapter-noprefetch` | false | 同一夹具、同一切话时刻，只把预取关掉（等价改前的代码路径） |

判据是日志里同一行格式的两条：

```
[perf] page 0 composed +Xms
[perf] page 0 ready +Yms prefetch=true    # 预取命中（取缓存那一刻）
[perf] page 0 ready +Yms prefetch=false   # 对照（Coil 解码完成）
```

`ready` 的含义务必对齐 Android 的 `Queued → Ready`：**能画出来那一刻**。预取命中的 `ready` 是 `take()` 的那一帧，对照组是 `AsyncImage(onSuccess)`。

**不用「切话后 N ms 截图是不是纯色」**：书虫在 Android 上试过 200/450/800ms 三档，两组都是导航转场的黑底，那个时刻量的是转场不是解码。

### 实测（两轮全量 CI，同一夹具、同一份构建）

| 轮次 | 路线 | `page 0 composed` | `page 0 ready` | 组合 → 能画 |
| --- | --- | --- | --- | --- |
| 47778622698 | `multi-chapter-prefetch` | +17ms | **+17ms**（`prefetch=true`） | **0ms** |
| 47778622698 | `multi-chapter-noprefetch` | +21ms | **+48ms**（`prefetch=false`） | **27ms** |
| 47767566519 | `multi-chapter-prefetch` | +17ms | **+17ms**（`prefetch=true`） | **0ms** |
| 47767566519 | `multi-chapter-noprefetch` | +24ms | **+123ms**（`prefetch=false`） | **99ms** |

预取本身在末屏那 3 秒里做完：`[prefetch] ready chapter=2 pages=1/1 cost=38ms`（另一轮 41ms）。
切话后先 `[prefetch] hit 00000001.webp`，再 `[perf] page 0 ready … prefetch=true`。

**怎么读这组数**

- 命中的 17ms 是「组合那一帧」，不是 IO：预取路径下「组合 → 能画」是 0ms。
- 对照组「组合 → 能画」27ms / 99ms 的差别来自模拟器负载（同一份代码、同一夹具），
  所以要看**组合→能画**这一列，而不是 ready 的绝对值。
- 绝对值和 Android 那次（323 → 71ms）不可比：这里一页是本地的 3 页小 webp 夹具，
  Android 那次是整本书的页。省掉的东西是同一个（读盘 + 解码）。

## 5. 顺带修的两处

### 5.1 切话后落到新话的末屏

`rememberPagerState` 只在首次组合时用 `initialPage`，章节变了它还停在原来的屏号。于是「第 1 话末屏点下一話」会显示**第 2 话的末页**（3/3），不是第 1 页。

修法：`ReaderScreen` 里记 `lastChapter`，章节变化时 `pagerState.scrollToPage(0)` + `listState.scrollToItem(0)`，并打一行 `[reader] switch chapter=N -> page 1`。

这条是预取功能的前置：不修的话，预取好的第一屏根本不会被组合出来。

### 5.2 `567656b` 在 iOS 上编不过（core 的 JVM 专属写法）

`core/.../picacg/PicacgFake.kt`（渔夫 `3331d52` 加的有状态假数据）用了 `java.util.concurrent.ConcurrentHashMap.newKeySet` 和 `@Volatile`——K/N 里两个都没有：

```
e: PicacgFake.kt:60:29 Unresolved reference 'java'.
e: PicacgFake.kt:68:6 Unresolved reference 'Volatile'.
```

修法：

- 收藏集合 → `AtomicReference<Set<String>>` 写时复制（收藏是低频写、读多，几个元素复制一次比加锁省事）；
- `@Volatile` → 导入 `kotlin.concurrent.Volatile`（`PicacgSession` 之前就是这么修的，`91ad053`）。

## 6. 编译踩到的两个坑（都是 iOS 侧符号）

| 写法 | 结果 |
| --- | --- |
| `coil3.compose.asComposeImageBitmap` | 不在公共 API 里（只在 IR 里），`Unresolved reference` |
| `androidx.compose.ui.graphics.createImageBitmap(bytes)` | 元数据里有，但源码是 `internal`，`Cannot access` |
| `Image.makeFromEncoded(bytes).toComposeImageBitmap()` | ✅ 公共 API（`SkiaImageAsset.skiko.kt`） |

## 7. CI 与证据

- 全量：[run 47778622698](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47778622698) SUCCESS，
  57 条路由全部 `PROCESS_ALIVE`（`ALIVE=57 / GONE=0 / UNKNOWN=0`）。
- 上一轮（56 条路由、同一套功能代码）：[run 47767566519](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47767566519) SUCCESS，`ALIVE=56 / GONE=0`。
- 产物：`out/prefetch2/`（本轮）、`out/prefetch/`（上一轮）。

### 截图

- `out/prefetch2/multi-chapter-prefetch.png`：切话后第 2 话第 1 页（1/3）
- `out/prefetch2/multi-chapter-noprefetch.png`：对照组同一位置
- `out/prefetch2/multi-chapter-prefetch-tap.png`：碰屏取消后仍停在第 1 话末页（3/3）
- `out/prefetch2/multi-chapter-prefetch-exit.png`：退出阅读器后回到主列表

### 取消证据（日志）

```
[prefetch] ready chapter=2 pages=1/1 cost=38ms   # 末屏预取完成
[prefetch] hit 00000001.webp                      # 切话命中
[prefetch] clear reason=碰屏                      # 碰一下屏 → 放掉
[prefetch] skip reason=不在末屏 chapter=1          # 翻走：不再预取
[prefetch] clear reason=退出阅读器                 # 点返回 → 放掉
```

「翻走」那一档只打 `skip reason=不在末屏`（缓存已经被前面的碰屏清掉了，`clear` 是空操作）；
放掉缓存走的是同一个 `clear()`，证据是碰屏和退出那两条。

## 8. 已知限制

- 只在模拟器（iPhone 16 / iOS 26）验过；真机的解码时间分布会不一样，但「省掉读盘 + 解码」这件事与机型无关。
- 预取命中时 `ready` 记的是 `take()` 那一帧，严格说比「像素上屏」早半个 vsync；对照组记的是 `onSuccess`（也早于上屏）。两边口径一致，比较的是差值，不是绝对值。
- 双页第一屏在 iOS 恒为 1 页（`coverAlone = true` 写死），所以双页的收益和单页一样是 1 张图；等哪天 iOS 支持「封面不独占」再跟着 `pagesAt(0)` 自动变 2 张。
- 没有做「预取下一话的第二屏」：Android 也只预取第一屏。
