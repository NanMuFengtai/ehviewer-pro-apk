# 同步的定期自动同步（2026-12-09）

原来只有设置页那个「立即同步」，用户得自己记得点。这一版加了自动同步，**默认关闭**。

## 一、三种频率

设置 → 高级 → WebDAV 同步 → 「自动同步」下拉：

| 选项 | 行为 | 调度 |
| --- | --- | --- |
| 关闭（默认） | 只响应「立即同步」 | 撤销周期任务 |
| 每天 | 每 24 小时一次 | `PeriodicWorkRequest(1440 min)` |
| 每 12 小时 | 每 12 小时一次 | `PeriodicWorkRequest(720 min)` |
| 每次启动 | 进程启动时跑一次 | 一次性任务，冷启动时排 |

映射写在 `AutoSync.kt` 的 `planFor` / `specFor` 里，纯函数、16 条单测。

**为什么默认关**：自动联网这事不该替用户默认打开。

## 二、约束

```kotlin
Constraints.Builder()
    .setRequiredNetworkType(if (wifiOnly) UNMETERED else CONNECTED)
    .setRequiresBatteryNotLow(true)
```

- **仅 Wi-Fi**（默认开）：`NetworkType.UNMETERED`，非计费网络才跑。手动同步不受这个约束。
- **电量不低**：同步不是急事，别在快没电时耗电联网。
- **退避**：`BackoffPolicy.EXPONENTIAL`，起点 30 分钟。

## 三、和下载抢网络：单向让路

**没有用互相排斥的锁**，而是「自动同步给下载让路」这一条单向规则：

```kotlin
if (!manual && DownloadManager.isBusy) return Result.retry()
```

为什么不做双向：
- 下载是用户当场点的、要立刻看到进度；
- 同步是后台的，晚半小时没关系；
- 互相让会让两边都卡住（下载等同步、同步等下载）。

`Result.retry()` 交给 WorkManager 按指数退避重排，不 `sleep` 占着线程。

**手动同步不让路**：用户点了「立即同步」就是明确意图，哪怕正在下载也要跑。

## 四、通知

| 场景 | 策略 |
| --- | --- |
| 自动同步产生冲突 | 提示一次，标题带冲突条数，正文告诉去 设置 → 高级 → WebDAV 同步 |
| 自动同步失败 | **不反复弹**，连续两次才提示一次，提示完计数归零 |
| 手动同步失败 | 不通知——用户就在界面上，结果直接显示 |

失败计数的流转有单测（`streakResetsAfterNotifying`：四次失败 → 恰好提示两次）。

**已知限制**：通知点击只打开 App，不能直接落到设置页的冲突区。App 是单 Activity + Compose
Navigation，精确跳转要给 MainActivity 加一套 startDestination 覆盖，改动面比这条通知大得多，
所以正文里写清去哪看。

## 五、幂等：重复设置不叠加

- 周期任务用**同一个唯一名字**（`webdav-auto-sync`）+ `ExistingPeriodicWorkPolicy.UPDATE`
  → 改频率/改网络约束是「改那一个」，不会叠出第二个；
- 一次性任务用 `webdav-sync` + `KEEP`（手动）/ `REPLACE`（每次启动）。

设备实证：设「每天」→ `periodic=[RUNNING#0b8b5264]`；再设「关闭」→ `periodic=[CANCELLED#0b8b5264]`
——**同一个 id** 被撤销，不是新建一个。

## 六、「每次启动」的两个细节（都是实测踩出来的）

### 1. 一小时内不重复跑

```kotlin
const val AUTO_SYNC_ON_START_MIN_INTERVAL_MS = 60 * 60 * 1000L
fun shouldSyncOnStart(lastAutoSyncAt: Long, now: Long): Boolean =
    lastAutoSyncAt <= 0L || now - lastAutoSyncAt >= AUTO_SYNC_ON_START_MIN_INTERVAL_MS
```

进程启动 ≠ 用户想同步：切出去被系统杀了、切回来就是一次「启动」，一小时里重启十次不该跑十次。

### 2. 启动时用 `REPLACE` 而不是 `KEEP`

**这是个真 bug，验证时踩到的**：第一次冷启动跑得好好的，我用 instrument 查状态（instrumentation
启动会 force-stop 进程）把任务打断了 → WorkManager 认为失败 → 进 30 分钟指数退避 →
之后再冷启动，`KEEP` 策略发现同名任务还在排队，**什么都不做**。表现就是「设置成每次启动，
但重启十次一次都没同步」。

改成 `ExistingWorkPolicy.REPLACE`：用户重启了 App 就该真排一次，不该等上一次的退避。

## 七、设备实证（emulator-5558，12-09）

`pm clear` 后重配，只读 `SyncHarnessTest#autoSyncStatus` / `#autoSyncOnStart`。

**「每次启动」真的触发并完成**（冷启动后不打断，等 50 秒）：

```
SYNC-HARNESS: AUTOSYNC mode=ON_START wifiOnly=true
  periodic=[]
  oneShot=[SUCCEEDED#477c39cc-74db-46fa-9a7b-a9f06fefbd49]
  lastAuto=1796778933594
  lastSync=1796778933575
  lastResult=推 0 条、拉 0 条，应用 0 条；补传了本机日志
```

服务端（`tools/webdav-test-server`）：

```
dirs:  ['/', '/ehviewer-pro', '/ehviewer-pro/devices',
        '/ehviewer-pro/devices/ba7afbe8-6700-44e6-a84e-46830cd2f823']
files: {'/ehviewer-pro/devices/ba7afbe8-.../ops.jsonl': 0}
counts: {MKCOL: 5, PROPFIND: 2, PUT: 1, GET: 4}
```

`lastAuto` 非 0 + `SUCCEEDED` + 服务端真出现了 `ops.jsonl`——**不是「调用了没报错」，是真的跑完了**。

**周期模式的排与撤**：

```
设「每天」→ mode=DAILY   periodic=[RUNNING#0b8b5264-e67d-42b9-abe4-29e2481fac53]
设「关闭」→ mode=OFF     periodic=[CANCELLED#0b8b5264-e67d-42b9-abe4-29e2481fac53]
```

**一个坑记下来**：`am start` 的 Activity 名要用 manifest 的 package，
`moe.tarsin.ehviewer.pro.debug/.ui.MainActivity` 会报 `does not exist`，
正确的是 `moe.tarsin.ehviewer.pro.debug/com.hippo.ehviewer.ui.MainActivity`。
这一条让我多花了一轮——前几次「冷启动」其实没起来，服务端当然没请求。

## 八、单测（16 条，`AutoSyncTest`）

| 分组 | 条数 | 覆盖 |
| --- | --- | --- |
| 频率 → 调度形态 | 6 | 四种模式、周期分钟数、未知值回落到关闭、周期不低于 WorkManager 下限 |
| 约束 | 2 | 仅 Wi-Fi → `UNMETERED`、关掉 → `CONNECTED`；电量不低恒为 true |
| 失败提示 | 2 | 第一次不提示、第二次提示；四次失败恰好提示两次 |
| 启动间隔 | 2 | 首次必跑、一小时内跳过、刚好一小时可跑 |
| 摘要文案 | 2 | 关闭、还没跑过 |
| 冲突计数 | 1 | null / 空 / 非 JSON / `[]` / 两条 |
| 幂等 | 1 | 同一模式重复算出同一 plan/spec |

**没测到的一层**：`PeriodicWorkRequest` 的构造。它要 WorkManager 的类加载和 Context，
JVM 单测里得挂 Robolectric，为「间隔填 1440 还是 720」这种映射不值当。所以把能出错的判断
全收进 `specFor` / `constraintsFor`，WorkRequest 只做搬运；设备上验的是真对象。

## 九、还差的

- 通知不能精确跳到设置页冲突区（见第四节）；
- 「每天 / 每 12 小时」的设备验证只到「周期任务排上了」，没等 12 小时看它真跑（时间成本），
  真跑那一下由「每次启动」的同一份 `doWork` 覆盖；
- 后台被系统杀掉后 WorkManager 会自己恢复周期任务，这条靠 WorkManager 本身，没专门验。
