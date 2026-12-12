# 阅读器 / 详情页 ×「六源连页 + 跨源搜索」路径验证（12-12）

码匠 12-12 派活：把「跨源搜索 / 连页切站」跟阅读器、详情页的路径打通并验证，重点是
返回栈别因为 pager 改成「返回退出应用」（用户红线）。

## 0. 验证对象与前提

- 被测包：`app-x86_64-debug.apk`，`versionName 1.0.83-SNAPSHOT`。来源是
  `D:\dev\EhViewerPro-mainwork` 工作区里的**未提交**连页改动（`SourcePager.kt` 等，文件最后改动 09:22），
  用它 09:36 构建出来的 debug 包。提交后的版本需要再跑一遍第 2 节。
- 机位：自建 AVD `pager`（`emulator-5562`，guests 模式，1080×2400/420dpi）。
  5560 上另有自动化在跑（09:44 把我的进程 force-stop 过），没在上面验，免得互相踩。
- 网络：模拟器 `-http-proxy http://127.0.0.1:7890`。E 站、nhentai、hitomi 可访；
  哔咔、禁漫需要账号，guest 下只验到「能进列表/详情」，阅读链路没走完。
- 全程手点 + `uiautomator dump` 取像素坐标，截图见 `docs/reader-pager-evidence/`。

## 1. 结论一览

| # | 路径 | 结果 |
|---|---|---|
| 1 | 跨源搜索结果 → 各源详情 → 阅读器 → 返回两次回列表，位置/筛选不丢 | ✅（nhentai、hitomi、E 站；E 站换源页当时报「失败」，走的列表入口） |
| 2 | 阅读器快捷条「换源」→ 同作品另一站 → 返回后原站列表还在 | ✅ 原站列表滚动位置、站点、数据都没丢 |
| 3 | 连页滑切后任意一站进阅读器再返回，进度/滚动不变；切走再切回不重新加载 | ✅ 列表滚动位置保持，切回无 loading、不回到第一页 |
| 4 | 详情/阅读器的返回栈不会「返回退出应用」 | ✅ 详情→列表、阅读器→详情→列表，逐步后退，未退出 |
| 5 | 顺带：往下滑标签条跟搜索条一起收起，上滑再出现 | ⚠️ 收起了，但回显时压在列表卡片上，见 3.2 |

## 2. 逐条证据

**路径 1（跨源结果 → 详情 → 阅读器 → 返回）**

1. `01-eh-list.jpg`：主内容页是六源连页，顶部标签条当前 E-Hentai。
2. `02-tab-click-nhentai.jpg` / `03-tab-click-jm.jpg`：点标签滑到 nhentai / 禁漫，不是新开页。
3. `08-reader-switch-all-sources.jpg`：阅读器长按 → 快捷条「Switch」→「搜 Eblana Negotiation · 全部源」，
   按源分段（nhentai 1 条、hitomi 1 条、绅士 0、E 站和哔咔当时失败）。
4. `09-search-result-hitomi-detail.jpg`：点 hitomi 结果进 hitomi 详情；`10-hitomi-reader.jpg` 进阅读器。
5. 返回两次回到结果页，再返回依次回到 nhentai 阅读器 → 详情 → 列表，见 `11-back-to-origin-list.jpg`。

**路径 2（阅读器换源后原站状态还在）**
nhentai 列表滚到第 5 屏左右 → 进详情 → 阅读器 → 换源 → hitomi 详情 → hitomi 阅读器 →
连按返回 4 次，落在 nhentai 列表**同一滚动位置**（首屏仍是 34P/51P/3P 三张），见
`04-back-to-list-same-scroll.jpg` 与 `11-back-to-origin-list.jpg` 对比。

**路径 3（连页切走再切回不重载）**
nhentai 滚到同一位置 → 右滑到 hitomi（`05-swipe-to-hitomi.jpg`）→ 左滑回 nhentai
（`06-switch-back-nh-no-reload.jpg`）：列表仍是原滚动位置，没有 loading 骨架、没有跳回第一页。
VM 挂在 NavBackStackEntry 上（各 ListScreen 的 `viewModel {}`），pager 只回收 ±1 页的组合，
所以数据还在；`rememberLazyGridState` 走 saveable，滚动位置也回来了。

**路径 4（返回栈红线）**
详情 → 返回 → 列表；列表 → 详情 → 阅读器 → 返回 → 详情 → 返回 → 列表。
`dumpsys activity activities` 每次都是 `MainActivity` resumed，没有一次退回 Launcher。
根因层面：`MainActivity` 的 `start` 固定成 `SourcePagerScreenDestination`（不再随
`Settings.contentSource` 变），NavHost 不会因为滑站重建，返回栈就不会被压成一层。

## 3. 发现的问题（都不在我分支能改的文件里，交码匠）

### 3.1 页序不一致：标签条顺序 ≠ pager 顺序（会影响点标签的手感）

- `SourcePager.kt`：`SOURCE_PAGER_ORDER = [EH, NHENTAI, HITOMI, HTMANGA, JM, PICACG]`
- `Sites.all = [EH, NHENTAI, JM, HITOMI, HTMANGA, PICACG]`，而 `SourceTabStrip` 默认用 `sourceKeys = Sites.all`

后果：从 nhentai 往右滑，落在 **hitomi**，可标签条上 nhentai 与 hitomi 中间夹着「禁漫」；
反过来点「禁漫」，pager 要**连滑 3 页**（hitomi→绅士→禁漫）才到，但视觉上只隔一格。
实测见 `05-swipe-to-hitomi.jpg`（滑一格后选中 hitomi，中间还空着禁漫）。

修法（一行）：pager 直接用 `Sites.all`，或标签条传 `SOURCE_PAGER_ORDER`——
两处顺序必须同源，别再各写一份。

### 3.2 标签条回显时压在列表卡片上（没有底色）

上滑让搜索条和标签条回显时，标签条是浮层、没有不透明背景，列表卡片会从标签之间透出来：
`12-tabstrip-overlap-bug.jpg`、`12b-tabstrip-overlap-bug2.jpg`（E-Hentai 胶囊直接压在
「[Yamakami Tadashi] OOT FemLink」标题上）。

原因是 `SearchBarScreen` 里 `topStrip` 只是 `Box(offset = searchBarOffsetY)` 跟着位移，
Scaffold 预留的顶部空间只算了搜索条高度，没有给标签条一个同高度的占位或底色。
建议：给标签条那一行（或整个 topBar Column）加 `background(MaterialTheme.colorScheme.surface)`
+ 顶部占位高度，收起时一起位移。

### 3.3 附带观察（不算 bug，供参考）

- E 站换源搜索当时返回「失败」（同一时刻列表和详情都正常）——网络/限流抖动，
  `SourceSearchApi` 的 EH 限流（并发 3 + 退避 1 次）在页面上有「重试」，行为符合设计。
- 哔咔、禁漫 guest 下没登录，只验到列表/详情入口，阅读链路没走完。
- 5562 首启时 System UI 报过 ANR（宿主同时在跑 4 个模拟器 + 各自构建），是环境卡，
  不是 app 崩，等它缓过来后所有路径都正常。

## 4. 复现（换机器时）

```bash
# 1) 装包（debug 包名 com.nmft.hentaiworld.app.debug）
adb -s emulator-5562 install -r -d app-x86_64-debug.apk
adb -s emulator-5562 shell monkey -p com.nmft.hentaiworld.app.debug -c android.intent.category.LAUNCHER 1

# 2) 登录页点 Guest mode（1080x2400 下约 789,1173）
# 3) 连页：点顶部标签 / 左右滑；标签坐标 y≈272，E-Hentai x≈165、nhentai x≈421、禁漫 x≈600
# 4) 详情 → Read → 返回两次，看是否回到同一滚动位置
adb -s emulator-5562 shell input keyevent KEYCODE_BACK
# 5) 阅读器长按呼出快捷条（540,1200 长按 900ms），Switch 在 x≈696,y≈2135
```

判定「真滑过去了」不要只看标题：比对内容区首屏条目文本 + 标签条选中态（这两张截图就够了）。
