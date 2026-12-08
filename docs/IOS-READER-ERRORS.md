# iOS 阅读器：异常路径

对齐书虫在 Android 上的异常路径审计（他那轮挖到两个白屏：错误页白字落浅底、`BitmapFactory`
对截断图返回 1×1 也当成功）。iOS 这边先把「看起来正常、其实没处理」的地方找出来。

## 1. iOS 原来是什么样

阅读页三条路由（本地文件 / E 站解析 / 直链）**全都没有错误态**：

| 情况 | 原来的表现 | 问题的性质 |
| --- | --- | --- |
| 本地文件读不出来 | 只显示一行灰字（无重试） | 半静默：能看见，但没法自救 |
| 本地文件解不出来（坏图） | `AsyncImage` 什么都不画、也不回调 | **白屏**：一整屏纯黑，像还在加载 |
| 解出来是 1×1 / 0 宽 | 当成成功，画一个点 | **假成功**：用户以为图就这样 |
| 直链加载失败（断网） | `HeaderImage` 没有错误分支，什么都不画 | **白屏** |
| 大图（10000×10000） | 预取里 `makeFromEncoded` 直接解像素 | 400MB 位图，OOM |

## 2. 改了什么

| # | 改动 | 位置 |
| --- | --- | --- |
| 1 | 统一的错误态：深底 + 浅色字 + 「重试」 | `ReaderPageError`（`ui/ReaderPageStates.kt`） |
| 2 | 本地页：读失败 / 解码失败 / 尺寸异常 三种文案 + 重试 | `LocalPageImage` |
| 3 | 网络页：失败可读、可重试（不再复用给封面用的 `HeaderImage`） | `ReaderNetImage` |
| 4 | 解码结果按宽高判可用（1×1 / 0 宽 / 2 万像素以上 / 40MP 以上 → 坏图） | core `DecodedImage` + `PageBitmapDecoder.ios.kt` |
| 5 | 清单 `bytes` 字段（可选，v1 不变）：下载完把每页字节数写进去 | `PagesManifest` + `IosDownloader.writeManifests` |
| 6 | 读盘时校验字节数：少 10% 以上判截断，整本回网络 | core `PageIntegrity` + `DownloadStore.pathsOf` |

**为什么错误页要固定深底**：阅读器容器本来就是深色（`0xFF111111`），但错误文字如果取
`MaterialTheme.colorScheme.onSurface`，在**浅色主题**下是深灰字，落在深底上等于看不见——
Android 那边就是白字落在浅底。所以这里写死 `0xFFDDDDDD` 配 `0xFF1A1A1A`，两头都不靠主题。

## 3. 判据（core 单测，本机能跑）

`PageIntegrityTest` 6 条：字节完全一致、90% 边界仍算完好、899/1000 判截断、空文件、老清单没有
`bytes` 就跳过、文件变大不算坏。

`DecodedImageTest` 4 条：正常页可用、1×1 / 1×800 拒绝、10000×10000 与 3 万宽拒绝、长条
（1200×12000）仍可用。

`:core:common:testAndroidHostTest` 全过。

## 4. 冒烟路由（构造目录，不碰真下载）

`reader-errors-*` 四条，全部在下载目录里造一个 3 页小本（第 1、3 页是复制来的好图，第 2 页按场景弄坏），
网络页一律用 `invalid.invalid` 探针地址——所以「界面显示出错误」只可能是错误态在工作。

| 路由 | 构造 | 期望 |
| --- | --- | --- |
| `reader-errors-missing` | 第 2 页文件删掉（清单仍记着它） | 日志 `missing page 2 … -> 回网络`；界面走网络错误页 |
| `reader-errors-corrupt` | 第 2 页截断到 40% | 日志 `corrupt page 2 … size=… expected=…`；界面网络错误页 |
| `reader-errors-broken` | 第 2 页同尺寸垃圾字节（大小对得上） | 完整性通过 → 本地页解码失败 → 「解码失败」+ 重试 |
| `reader-errors-manifest` | `pages.json` 写成非法 JSON | 清单读不出来 → 回网络 → 网络错误页 |

## 5. 实测（[run 47947710655](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47947710655)，71 条路由 `ALIVE=71 / GONE=0 / UNKNOWN=0`）

```
# 缺页
[download] missing page 2 err-missing -> 回网络
[smoke] errors kind=missing localPages=null
[reader] net page 0 failed: 未能找到使用指定主机名的服务器。      ← ErrorText 截成一句

# 截断
[download] corrupt page 2 err-corrupt size=3884 expected=9712 -> 回网络
[smoke] errors kind=corrupt localPages=null

# 同尺寸坏图（完整性放行 → 解码失败）
[smoke] errors kind=broken localPages=3
[reader] local page 1 decode failed 00000002.webp: Failed to Image::makeFromEncoded

# 清单损坏
[smoke] errors kind=manifest localPages=null
```

截图（`out/err2/`）：

| 文件 | 内容 |
| --- | --- |
| `reader-errors-broken.png` | 第 2/3 页：「第 2 页解码失败（Failed to Image::makeFromEncoded）」+ 提示 + 重试；其余页正常 |
| `reader-errors-missing.png` | 第 1/3 页：「第 1 页加载失败：未能找到使用指定主机名的服务器。」+ 重试 |
| `reader-errors-corrupt.png` | 同上（整本回网络） |
| `reader-errors-manifest.png` | 同上（清单读不出来） |

**第一版的错误文案是整屏 NSError 转储**（`Error Domain=NSURLErrorDomain Code=-1003 …UserInfo={…}`），
截图里占满了整页——所以补了 core 的 `ErrorText.short`：Apple 错误取 `NSLocalizedDescription`、
其余取首行、80 字封顶，`ErrorTextTest` 5 条。

## 7. 清单换成 core 的类型（e7038be 之后）

书虫那笔把 `DownloadManifest` / `ManifestPage` / `DownloadManifests` 挪进了 `core/common`，
iOS 这轮把手写 JSON 删掉，改成一层薄适配（`PagesManifest` 只剩）：

```kotlin
fun read(dir): DownloadManifest?                    = DownloadManifests.read(dir)
fun write(..., pageBytes: List<Long?> = emptyList()) = DownloadManifests.write(dir, DownloadManifest(...))
```

三个连带改动：

1. **`ManifestPage.ext` 现在是 `String?`**：`pathsOf` / `CbzExporter` 用 core 的
   `normalizeExtension(ext) ?: extensionFromUrl(url) ?: DEFAULT_DOWNLOAD_EXT` 兜底，
   和 core 的 `isComplete` 同口径；
2. **夹具也写 `bytes`**：`ChapterFixture` 造多话目录时按磁盘实际大小写进清单，
   这样多话本的完整性校验也走真实路径（不是靠「没有 bytes 就跳过」蒙混过去）；
3. **断点续传补字节数**：`writeManifests` 在计划时读已落盘页的大小、下载收尾再写一次，
   已下的页先填、没下的留 null 下次补（这就是书虫要求的「续传时先填已有页」）。

**一处和旧文件不完全一样的地方**：core 的 Json 没关 `explicitNulls`，所以会写出
`"chapterId":null` / `"bytes":null`，而旧的手写实现是**省略**这两个键。读端两种都吃
（`ignoreUnknownKeys` + 可空字段），内容等价、字节数略大。要字节级一致的话，core 的
`DownloadManifests.json` 加一行 `explicitNulls = false` 即可——那是 core 的改动，等码匠批。

`DownloadManifestsTest`（core，本机可跑）5 条钉兼容性：旧格式单话（无 chapterId/bytes）、
旧格式多话（有 bytes、也有缺 bytes 的页）、未知版本拒绝、round-trip 字段不丢、`version`/`savedAt` 必写。

### 前后文件对比（同一本、同一话）

旧（iOS 手写 JSON，`out/err2/`，上一轮）：

```json
{"version":1,"site":"hitomi","galleryId":"999001","title":"第1話 前編","chapterId":"1",
 "pages":[{"url":"local://fixture/999001/0/0.webp","headers":{},"ext":"webp"}, …],
 "savedAt":1796689920972}
```

新（core 的序列化，`out/manifest/`，本轮）：

```json
{"version":1,"site":"hitomi","galleryId":"999001","title":"第1話 前編","chapterId":"1",
 "pages":[{"url":"local://fixture/999001/0/0.webp","headers":{},"ext":"webp","bytes":9712}, …],
 "savedAt":1796698710042}
```

字段顺序、字段名、取值都一样；差别只有两处，都是有意为之：

1. 每页多了 `bytes`（本轮要求，下载器/夹具都会写）；
2. `chapterId` 为空时新格式写 `"chapterId":null`，旧格式**省略**这个键（见 `err-*` 那几份）。

实测 [run 47968509946](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47968509946)
SUCCESS，**71 条路由 `ALIVE=71 / GONE=0`**，产物 `out/manifest/`——单话（`4383139-ISH BARBARIA`，
真实下载、`bytes=9712`）和多话（`999001` 两话各一份、`chapterId` 有值、三页字节数各不相同）都读得回。

## 8. 已知限制

- **超大图没有真造 10000×10000 的文件**：编码一张 400MB 的位图本身就是我们要避免的 OOM，
  这条路只有 core 单测（`DecodedImage.isUsable`）+ 预取解码前的尺寸闸。真机要验可以丢一张进去。
- 条漫的占位高度依赖 `PageRef.width/height`，本地清单里没有这两个值，所以条漫的错误页高度是
  按 0.7 比例估的，不是按真实图。
- `bytes` 字段和书虫那笔（core 的清单类型）字段名一致（`bytes`，可选），但 iOS 的 `pages.json`
  是 JsonObject 手写的，两边**规则**共用 `PageIntegrity`，**格式**各自维护——等他那边合进 core 后
  可以再收一次。
- 错误页目前不能「重新下载这一页」，只有重试/回列表重新下载；单页重下要等下载引擎支持按页补。
