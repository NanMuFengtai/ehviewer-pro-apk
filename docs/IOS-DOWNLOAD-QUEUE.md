# iOS 下载队列

状态：代码与单测完成，冒烟结果见 §6。对齐码匠这轮的要求：一次一本（iOS 平台限制），但要有
「队列中 N 本、当前第 M 本」、能全部暂停/继续/取消、跨页面存活、单本失败不中断。

上一轮的多选批量是「串行循环 4 次 `IosDownloader.download`」——能下，但用户看不到进度、
也没法统一停。这轮把它换成真正的队列。

---

## 1. 判据在 core（纯函数，两端可用）

`core/common/.../download/DownloadQueue.kt`：

```kotlin
enum class QueueItemStatus { PENDING, RUNNING, DONE, FAILED }
data class QueueItem(site: String, galleryId: String, title: String, status, attempts)
data class DownloadQueueState(items, paused, cancelled)
object DownloadQueues { enqueue / startNext / markDone / markFailed / requeue / pause / resume / cancel / retryFailed }
```

规则（每条都有单测）：

| 规则 | 说明 |
| --- | --- |
| 入队去重 | 按 `site:gid`，已在队列里的（无论什么状态）不重复加 |
| 运行中再入队 | 只追加到队尾，不动正在跑的那本，序号不跳 |
| 一本跑完才取下一本 | `startNext` 在「已有 RUNNING」时原样返回 |
| 暂停 | 在跑的那本**退回排队**（不是失败），断点由下载引擎扫目录继续；`attempts` 会保留 |
| 失败 | 只改它自己的状态，队列继续取下一本 |
| 取消 | 清空整队，`cancelled=true`；再入队时标记清掉 |
| 失败重试 | 失败项改回 PENDING，顺序不变 |
| 显示序号 | `displayIndex = 已处理数 + (在跑 ? 1 : 0)`，UI 直接用它说「队列 2/3」 |

`QueueItem.site` 用**字符串**而不是枚举：这个类型在 core，而站点枚举两端各自定义
（Android `SiteKey`、iOS `Site`），core 只认名字。

单测 `DownloadQueueTest` **10 条**，本地 `:core:common:testAndroidHostTest` 全过（core:common 292 条）。

---

## 2. 平台侧：`IosDownloadQueue`

`shared/.../download/IosDownloadQueue.kt`：

- **状态是一个单例 Compose state**（`val state = mutableStateOf(DownloadQueueState())`）：
  下载页、详情页下载区读的都是同一份，所以「跨页面存活」不需要事件总线或传参；
- 串行 `await IosDownloader.download(...)`，一次一本；
- 每本下载内部已经有 `BackgroundTask`（`beginBackgroundTask`）宽限期——队列本身不需要再拿一次；
  退后台被挂起不算失败，回来协程接着跑；
- 取消/暂停靠 `job.cancel()` + core 的状态转移；`CancellationException` 单独 catch，
  **不能**被 `runCatching` 吞成「失败」（那会把暂停记成失败）；
- 日志：`[queue] enqueue / start / done / failed / paused / stopped / idle`。

```
[queue] enqueue add=2 total=0->2 keys=HITOMI:4380650,HITOMI:999003
[queue] start HITOMI:4380650 index=1/2 pending=1 attempts=1
[queue] done HITOMI:4380650 progress=1/2 failed=0
[queue] start HITOMI:999003 index=2/2 pending=0 attempts=1
[queue] failed HITOMI:999003 state=失败，继续下一本
[queue] idle done=1 failed=1 pending=0 total=2 paused=false
```

---

## 3. UI

**下载页**：批量「开始」不再是循环下载，而是把选中项转成 `QueueItem` 入队（`[select] batch queue`）。
列表顶部多一块队列横幅（队列空且无失败项时不渲染）：

```
队列 1/2
正在下载：队列·18 页
完成 0 · 失败 0 · 排队 1
[全部暂停]  [取消队列]
```

暂停后横幅变「已暂停 · 点继续从断点接着下」，并出现「重试失败 N」；
卡片上属于队列且失败的那本会多一行红字「队列：失败（可点顶部『重试失败』重排）」。

**详情页**：下载区底部多一行紧凑状态 `队列 2/3 · <书名>` + 暂停/继续小按钮——不用回下载页确认。

---

## 4. 跨页面 / 后台

- 跨页面：单例 state，天然共享；切站点、进出详情都不影响；
- 后台：`IosDownloader.download` 内部已经 `BackgroundTask.begin()/end()`，退出后台的几十秒宽限期内继续写盘；
  宽限期用完系统挂起进程，协程跟着停——**挂起不算失败**，回前台继续；
- 进程被杀：队列状态是内存里的（不持久化），这一轮没做「重启恢复队列」——
  已完成/在下的书本身在 `DownloadStore` 里有状态，重启后卡片显示「已暂停」，用户重选再入队即可。

---

## 5. 冒烟入口

| 路由 | 做什么 |
| --- | --- |
| `downloads-queue` | 入队 2 本：[4380650（18 页，真下）, 999003（假条目，必然失败）]；8 秒截「下载中」，40 秒截结果 |
| `downloads-queue-cancel` | 同样入队，3 秒全部暂停 → 再 3.5 秒取消清队；6 秒/12 秒各截一张 |

第一本证明「跑完 → 自动开始第 2 本」，第二本证明「失败只标那一本、不阻塞」。

---

## 6. 实拍与结果（待回填）

> run id、`[queue]` 日志、四张截图。

---

## 7. 已知限制

- **一次一本**：iOS 没有前台服务，并发下载只会同时被系统挂起；队列的意义是「有序 + 可观测 + 可暂停」，
  不是提速；
- **队列不持久化**：进程被杀后队列清空（已下载的页还在盘上，重选入队会从断点继续）；
- **暂停的粒度是「整队」**：没有单本暂停（Android 也是批量语义）；
- **`attempts` 只记次数**，不做自动退避重试——失败要用户点「重试失败」。
