# iOS 下载页：多选与批量操作

状态：代码与冒烟完成（本轮 CI 结果见 §5）。对齐 Android 已经验过的那套（`MULTI-SOURCE-DOWNLOAD.md` §14）。

iOS 原来的下载页只有单本操作：点卡片进详情/阅读器，卡片上「下载 / 暂停 / 继续 / 删除 / 导出 CBZ」。
这轮补上选择态与批量动作。

---

## 1. 交互（对齐 Android）

| 动作 | iOS 现在的行为 |
| --- | --- |
| 长按卡片 | 进选择态并选中这一本；顶栏变「已选 N」 |
| 选择态点卡片 | **切换选中**，不再进详情 |
| 顶栏「全选」 | 选中**当前可见**的全部条目 |
| 顶栏「退出」 | 清空选中、退出选择态 |
| 顶栏「导出」 | 批量导出 CBZ（选中项里已下完的那些） |
| FAB | 选择态下变成批量菜单：开始 / 暂停 / 删除 / 导出 CBZ |
| 退出选择态 | 清空选中；条目消失（删掉、切站点）时只保留可见项的选中 |

和 Android 的一处**有意的不同**：Android 用「FAB 展开一列动作」，iOS 这里保留 FAB 但把动作收进一个小卡片
（`批量` → 展开四项）。语义一样，理由是 iOS 的 FAB 更大、直接纵向排四项会盖住列表底部的卡片。

### 1.1 提前规避的坑：长按被内层可点区域吃掉

Android 那边踩过一次：卡片是「外层 `CrystalCard(onClick/onLongClick)` + 里面一个封面 `Card(onClick)`」，
**内层 Card 是第二个可点区域**，长按落在封面（卡片最大的一块）时被它消费，外层永远收不到，
所以「多选进不去」。iOS 这张卡本来就没有内层可点区域，这轮直接把 `combinedClickable`
挂在**整张卡**上，不给以后加缩略图留下同样的坑：

```kotlin
ElevatedCard(
    shape = RoundedCornerShape(12.dp),
    modifier = Modifier.fillMaxWidth().combinedClickable(
        onClick = { if (selecting) toggleSelection(entry, "tap") else onOpen(...) },
        onLongClick = { if (selecting) toggleSelection(entry, "longPress") else enterSelection(entry, "longPress") },
    ),
)
```

选择态里每张卡的单本按钮（下载/暂停/删除/导出）会隐藏，免得和批量动作混在一起。

---

## 2. 批量动作

| 动作 | 实现 | 备注 |
| --- | --- | --- |
| 开始 | 选中的非完成项转成 `QueueItem` **入队**（2026-12-09 改成队列，见 `IOS-DOWNLOAD-QUEUE.md`） | iOS 同时只跑一个任务；队列给出「队列 2/3 · 当前哪本」和统一暂停/取消 |
| 暂停 | `IosDownloader.pause()` | 单任务引擎，暂停就是停当前这本 |
| 删除 | 逐本 `DownloadStore.remove(...)` + 先 `pause()` | 与单本删除同一条路径 |
| 导出 CBZ | 逐本 `CbzExporter.export(...)`，累计页数/字节 | 多本只弹第一个包（iOS 分享面板一次一个文件），其余已在下载目录里 |

导出时按钮文案会变「导出中…」，完成后在列表顶部给一行「已导出 N/M 本 · X 页 · Y MB」；
没有已下完的条目时直接说「选中的里没有已下完的」，不会静默什么都不做。

---

## 3. 日志（判据）

和 Android 的 `DownloadSelection` 同口径，一条 `[select]` 包含动作、gid、前后计数、是否在选择态：

```
[select] select gid=4383139 how=longPress count=0->1 active=true site=HITOMI
[select] toggle gid=999003 how=tap count=1->2 active=true site=HITOMI
[select] selectAll visible=4 count=2->4 active=true site=HITOMI
[select] exit reason=smoke count=4->0 active=false site=HITOMI
[select] retain visible=3 count=4->3 active=true site=HITOMI     ← 条目消失后只保留可见项
[select] batch delete removed=4 targets=4
[select] batch export ok=1 targets=1 pages=6 bytes=...
[select] batch start targets=1 selected=1
```

`reason=` 覆盖所有退出点：`topBarExit` / `smoke` / `batchDelete` / `batchStart` / `站点切换`。

---

## 4. 冒烟入口

三条路由（正式包 `smokeSelect` 恒 false、`smokeBatch` 恒 null）：

| 路由 | 做什么 |
| --- | --- |
| `downloads-select` | 长按第 1 本 → 2.5 秒后点第 2 本 → 2.5 秒后全选 → 2.5 秒后退出 |
| `downloads-select-export` | 同样选完之后执行批量导出（会弹系统分享面板） |
| `downloads-select-delete` | 同样选完之后执行批量删除（**排在所有路由最后**，删完不会影响其它路由） |

夹具是 4 本：真实下载的 hitomi 4383139（已下完）+ 两话本 + 两本只登记、不落文件的假条目
（`999003` / `999004`）——「全选」才有东西可选，假条目没有清单，导出会自己跳过。

四步走的是和真实手势**同一批函数**（`enterSelection` / `toggleSelection` / `selectAllVisible` /
`exitSelection`），不绕过 UI 逻辑；这也正是 Android 那轮「冒烟改状态但 UI 没变」假绿的防范。

---

## 5. 实拍与结果

冒烟 [run 48054051039](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/48054051039)：**SUCCESS，89 分 49 秒**，
**`ALIVE=83 / GONE=0`**（原来 80 条，本轮 +3）。

### 5.1 长按 → 点第二张 → 全选 → 退出

日志（四步，走的是和真实手势同一批函数）：

```
[smoke] downloads-select route=downloads-select entries=8
[select] select gid=999004 how=longPress count=0->1 active=true site=HITOMI
[select] toggle gid=999003 how=tap count=1->2 active=true site=HITOMI
[select] selectAll visible=8 count=2->8 active=true site=HITOMI
[select] exit reason=smoke count=8->0 active=false site=HITOMI
```

连拍 12 张里挑出的三帧：

![长按后：顶栏「已选 1」，选中项打勾，导航键变「退出」，右侧「全选 / 导出」](D:/dev/EhViewerPro-ios/out/sel/downloads-select-3.png)
![点第二张：已选 2](D:/dev/EhViewerPro-ios/out/sel/downloads-select-4.png)
![全选：已选 8（当前可见的全部）](D:/dev/EhViewerPro-ios/out/sel/downloads-select-5.png)

第四步「退出」之后列表回到无选择态（顶栏变回「下载（8）」、勾选圈消失）。

> 列表里是 8 本而不是 4 本：前面的异常路径路由（`err-broken` / `err-corrupt` / `err-missing` /
> `err-manifest`）也在同一个安装里登记了条目。「全选 = 当前可见」本来就是这么定义的，正好拿它们当边界。

### 5.2 批量导出

```
[select] smoke batch=export selected=[HITOMI:4383139, HITOMI:999001, HITOMI:999003, HITOMI:999004,
         HITOMI:err-broken, HITOMI:err-corrupt, HITOMI:err-manifest, HITOMI:err-missing]
[select] export failed err-manifest: 这本没有下载目录或 pages.json
[select] export failed err-missing: No such file or directory
[select] batch export ok=4 targets=6 pages=18 bytes=743313
```

选 8 本里：2 本未下载（没有清单，直接不算目标）、4 本成功、2 本失败（`err-manifest` 没清单、
`err-missing` 文件被删）——**单本失败不影响其它本**，最后弹系统分享面板：

![批量导出完成，分享面板里是第一个包（30 KB）](D:/dev/EhViewerPro-ios/out/sel/downloads-select-export.png)

### 5.3 批量删除

```
[select] batch delete removed=8 targets=8
[select] exit reason=batchDelete count=8->0 active=false
```

![删完：下载（0）+ 空态文案](D:/dev/EhViewerPro-ios/out/sel/downloads-select-delete.png)

这条路由**排在所有路由最后**：它会把那 8 条都删掉，后面没有依赖下载目录的路由了。
（同一次运行里 `downloads-cbz`、`picacg-dl-*`、`hitomi-read-local` 这些早跑完了。）

---

## 6. 已知限制

- **批量开始走队列、一次一本**：iOS 单任务引擎，选 4 本会一本一本下，总时长和单本没区别；
  队列横幅能看进度、能统一暂停/取消（详见 `IOS-DOWNLOAD-QUEUE.md`）；
- **多本导出只弹第一个包**：分享面板一次只能带一个文件，其余的包在下载目录里（列表里的「已导出 N/M」能看到数量）；
- **没有「移动到标签」**：iOS 的下载页本来就没有标签体系（标签是 Android 的 Room 表），这条 iOS 侧不做；
- **选择态不跨站点保留**：切站点等于换了一个列表，按「只保留可见项」的规则自然清空。
