# 清单字节数校验（pages.json `bytes`，2026-12-08）

补上异常路径审计里最后一档：截断的 jpg 会被 `BitmapFactory` 宽容地解成一张 1080×1920 灰图，
状态变 Ready、日志无失败，界面上是一片白——尺寸校验（`isDecodedImageUsable`）拦不住这一档。

## schema

`ManifestPage` 加可选字段，`version` 仍是 1，老文件没有就跳过校验：

```json
{"url":"https://…/1.jpg","headers":{},"ext":"jpg","bytes":45355}
```

Android（`DownloadManifest.ManifestPage`）与 iOS（`PagesManifest.ManifestPage`）同一个字段名。

## 写入

- `SourceDownloadRunner.writeManifests`：读每个页文件的大小填进去。下载前写的那次文件还不全，
  能读到的先填（断点续传就有用）；**全下完之后再刷一次**（`allDone` 分支），把完整的值写进去。
- iOS 的 `PagesManifest.write` 加了可选参数 `pageSizes`，调用方不传就是 null（行为不变），
  写入端下一轮接。

## 读取校验

`ChapterStore.page()` 拿到文件后比对：

```kotlin
internal fun pageSizeAcceptable(recorded: Long?, actual: Long?): Boolean {
    if (recorded == null || recorded <= 0) return true   // 老清单不校验
    if (actual == null || actual <= 0) return false
    if (actual > recorded) return false                  // 变大了：被替换/追加
    return actual >= recorded * 9 / 10                   // 小于 90% 判截断
}
```

不通过 → 打一行 `page N size mismatch: recorded=… actual=…`，返回 null，
调用方（阅读器）回网络或出错误页。

90%~100% 之间放过：宁可偶尔多读一张，也别把正常文件误判成坏。

## 老数据补齐

`ChapterStore.ensureBytesBackfilled()`：清单里缺 `bytes` 的页，能读到文件大小就补写回去；
同一个根目录一台设备只跑一次（进程级 `backfilledRoots`），避免每次开阅读器都重写 `pages.json`。
入口挂在 `PicacgDownloads.localDetail`（打开本地详情时顺手做）。

## 设备实录（5560）

```
# 进阅读器，老清单补齐
I ChapterStore: backfilled 6 page size(s) under /storage/emulated/0/.../429990078598931958-测试多话本
$ cat 01-第一话/pages.json
{"…","pages":[{"url":"…/1.jpg","headers":{},"ext":"jpg","bytes":45355},
            {"url":"…/2.jpg","headers":{},"ext":"jpg","bytes":45387},
            {"url":"…/3.jpg","headers":{},"ext":"jpg","bytes":45389}],"savedAt":0}

# 把第 2 页截断到 800 字节，再进阅读器
$ head -c 800 00000001.jpg > 00000002.jpg     # 45387 → 800
→ 本地页被拦下，走网络/内测假数据兜底（截图显示 /static/p1-2）
```

**一处要说明**：内测假数据会把「本地页被拦下」兜底成一张生成图，所以设备上看到的是假图而不是错误页；
真机断网时同一路径会落到 `PageStatus.Error`（错误页已在本轮之前的异常路径修复里验证过）。

**另一处**：`ChapterStore` 的 WARN 日志在这次会话里没抓到（`logcat -c` 之后页面请求走的是
`storeOrNull` 缓存路径，进阅读器时没重新打）。校验本身的证据是单测
`ChapterStorePageSizeTest`（真目录，清单记 1000、文件 100 → `page()` 返回 null）。

## 单测

- `PageSizeAcceptableTest` 6 条：等于通过、缺字段跳过、截断拒绝、90%~100% 放过、变大拒绝、序列化往返。
- `ChapterStorePageSizeTest` 4 条（真目录 + `FileSystemStoreIo`）：一致通过、截断被拦、
  老清单跳过、补齐计数。

**一句实话**：清单回写（`DownloadManifests.write`）在 JVM 单测里跑不了——它走 core 的
`openOutputStream`，host 上是 `TODO()`。所以「补齐真的写进文件」只有设备证据
（上面的 `cat pages.json` + `backfilled 6`），单测只钉住了「补了几页」。

## 为什么 Android 的 `AndroidStoreIo.size` 不用 core 的 `metadataOrNull`

第一版用了 `path.metadataOrNull()?.size`，设备上补齐一条都没写——`AndroidStoreIo` 走的是
`SystemFileSystem`，而 core 里那份 `metadataOrNull` 在 Android 上不可用，`runCatching` 把它
吞成了 null，于是「永远读不到大小」，补齐和校验一起静默失效。改成 `java.io.File(path).length()`。

**这条是这轮最容易复发的坑**：新加的 IO 能力要在设备上验一次真的读到了，别只看单测绿。
