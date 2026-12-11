# 阅读器统一快捷操作条（feat/reader-quickbar）

> 2026-12-11 · 书虫
> 组件：`app/src/main/kotlin/com/hippo/ehviewer/ui/common/QuickActionBar.kt`
> 接线：`app/src/main/kotlin/com/hippo/ehviewer/ui/reader/ReaderScreen.kt`

## 1. 用户要什么、我改成了什么

用户 12-11 原话：左滑快捷栏和切换栏要「统一化」，像 PicaComic 那样一套壳子装五个源；
码匠派给阅读器的判据是「五处共用同一组件，图标、顺序、长按行为一致；没有对应能力时置灰而不是消失」。

| 项 | 决定 |
|---|---|
| 动作集合 | 收藏 / 下载 / 分享 / 换源 / 详情，顺序固定 |
| 不出现在条上的动作 | 页面级的「重试 / 看原图 / 复制 / 保存 / 另存为」仍在，挂在条下面「本页操作」一行 |
| 呼出手势 | **长按页面**（不是左滑） |
| 置灰 | 能力缺失时 `enabled = false`，五个位置一个不少 |
| 动效 | 底部上滑 160ms + 淡入，收起 130ms；不用弹簧、不回弹过冲；不铺白色/半透明遮罩 |

### 为什么不是左滑

阅读器里横滑**已经是翻页**：单页模式左滑是下一页、右滑是上一页（RTL 反过来），双页/条漫同理。
把它拿来做快捷栏，等于牺牲最核心的阅读手势。长按在这个页面原本是「页面菜单」，
本来就是一个低频、入口性质的手势，正好拿来当快捷栏的总入口——**页面菜单没有删**，
改成条下面那行「本页操作」，老用户的操作路径还在（设置里关掉 `readerLongTapAction` 就只剩五个统一动作）。

## 2. 组件契约（给列表 / 详情 / 下载页 / 历史页复用）

```kotlin
@Composable
fun QuickActionBar(
    actions: List<QuickAction>,
    onAction: (QuickAction) -> Unit,
    modifier: Modifier = Modifier,
    orientation: QuickActionOrientation = QuickActionOrientation.Horizontal,
)
```

- `QuickAction` 是 sealed，五个分支：`Favorite / Download / Share / SwitchSource / Detail`。
  - `id`：`QuickActionId` 枚举，**顺序就是渲染顺序**（收藏→下载→分享→换源→详情）。
  - `icon`：写在 sealed 分支里，调用方改不了——这就是「五处同一组图标」的保证。
  - `label`：调用方传 `stringResource(...)`，各页文案可以按语境微调。
  - `enabled` / `selected`：置灰、收藏选中态。
- `QuickActionBar` 渲染前会再 `orderQuickActions()` 排一次，传乱顺序也画不乱。
- `buildQuickActions(...)` 是纯函数，单测钉住顺序与置灰语义；各页建议直接用它拼，别手写 `listOf`。
- 每个动作带 `testTag("quick-action-<id>")`（小写），仪器测/脚本好定位；条本身是 `quick-action-bar`。

外观（M3）：
- 容器：`surfaceContainerHigh`，`RoundedCornerShape(26.dp)`，`tonalElevation = 2.dp`，`shadowElevation = 6.dp`；
- 单项：宽 58dp、上下 7dp，图标 24dp + `labelSmall` 文案；
- 选中：`primary`；可用：`onSurfaceVariant`；置灰：`onSurface` 38% 透明；
- 点击用 `Modifier.clickable(role = Role.Button)`，带默认 ripple；置灰时 `enabled = false`（语义也是 disabled）。

## 3. 阅读器里的接线

`ReaderScreen.kt`：

1. **呼出**：`PagerViewer/WebtoonViewer` 的长按（`onSelectPage`）现在走
   `quickBarVisible = true`，同时暂停自动翻页、取消自动进下一话倒计时。
2. **动作实现**：
   - 收藏：`toggleFavoriteQuick(galleryInfo)`（`CommonOperations.kt`）。一次点击切换、不弹夹子选择框；
     已收藏→取消，未收藏→有默认夹进默认夹、否则写本地。走 `FavouriteStatusRouter.notify`，
     和详情页是同一条通道，所以「阅读器里点收藏，回详情页状态同步」是天然的，不靠额外刷新。
   - 下载：`startDownload(false, info)`，复用现有下载流程（标签选择、队列都在里面）。
   - 分享：`shareImage(当前页, info)`，和长按页面菜单里的分享同一条路径。
   - 换源：`SourceResearchScreenDestination(source, query)`，E 站标题先过 `EhUtils.extractTitle`。
   - 详情：外层按 `ReaderScreenArgs` 拼路由（E/N/JM/H/绅士/哔咔各一条），archive 没有详情所以置灰。
3. **收起**：点画面、按返回键、切走页面都会收；返回键用 `BackHandler` 拦截，先收条再退阅读器。
4. **面板结构**：`QuickActionBar` +（`readerLongTapAction = true` 时）一行「本页操作」`TextButton`。
5. **动效**：
   ```kotlin
   enter = slideInVertically({ it + 24 }, tween(160, easing = FastOutSlowInEasing)) + fadeIn(tween(120))
   exit  = slideOutVertically({ it + 24 }, tween(130, easing = FastOutSlowInEasing)) + fadeOut(tween(100))
   ```
   没有弹簧、没有 overshoot；底下是 `fillMaxSize().clickable(indication = null)` 的透明层，只负责收起。

## 4. 能力矩阵（现状）

| 动作 | E 站（Gallery args） | hitomi / 绅士 / 哔咔 / nhentai / 禁漫 |
|---|---|---|
| 收藏 | ✅ 网络夹或本地（未登录自动只写本地） | ⛔ 置灰（阅读器参数里没有可收藏的实体，见限制） |
| 下载 | ✅ | ⛔ 置灰（同上） |
| 分享 | ✅ 当前页图片 | ✅ 当前页图片 |
| 换源 | ✅ | ✅（禁漫不在换源重搜支持范围，置灰） |
| 详情 | ✅ | ✅（按 args 拼各自详情路由） |

## 5. 单测与设备脚本

- 单测：`app/src/test/kotlin/com/hippo/ehviewer/ui/common/QuickActionBarTest.kt`（6 条）
  - 固定顺序、文案绑定、乱序纠正、置灰不消失、只有收藏带选中态、收藏图标随状态变。
- 快照单测更新：`ReaderHarnessSnapshotTest` 加了 `quickBar=` 字段。
- harness（app 内广播，不杀进程）新增步骤：

  ```bash
  R=moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
  adb shell am broadcast -a moe.tarsin.ehviewer.pro.READER_HARNESS \
    -e steps "quickbar,state,quick:favorite,state,quickclose,state"
  ```

  `state` 行里多一个 `quickBar=`：
  `hidden` 或 `visible:favorite:on:sel,download:on,share:on,switch_source:on,detail:on`。

## 6. 已知限制

1. **非 E 站阅读器里收藏/下载置灰**：`ReaderScreenArgs.Hitomi/Picacg/Jm/Nhentai` 只带 id，不带 `BaseGalleryInfo`；
   要补得让各源阅读器参数携带可收藏实体（或按 id 回查实体），属于数据层改动，没有在这次的范围里硬做。
2. **换源重搜的关键词**：E 站用 `EhUtils.extractTitle` 剥标题，别的源直接用原标题；搜不到时是内容问题，不是入口问题。
3. **页面动作位置变了**：以前长按直接出页面菜单，现在多一层「本页操作」。这是把五个统一动作放到第一层换来的代价；
   设置里 `readerLongTapAction` 关掉则完全不显示这一行。

## 7. 真机（模拟器）验证 · 2026-12-11

设备：**emulator-5562**（独立新建的 AVD `quickbar`，1080×2400 / 420dpi / android-34，guest 模式）。
没有用 5560，因为验证时那台机器上有人在测 `com.nmft…` 新包，我不抢前台。

| # | 判据 | 结果 | 证据 |
|---|---|---|---|
| 1 | 长按页面呼出快捷条 | ✅ 5 个图标从底部浮出 | `quickbar-open.jpg` |
| 2 | 图标顺序：收藏→下载→分享→换源→详情 | ✅ `uiautomator` 里 content-desc 依次是 Favourite / Download / Share / Switch / Details | 见下方 dump |
| 3 | 点收藏，状态变 | ✅ 空心 → 实心，提示「Added to favorites」 | `favorite-on.jpg` / `favorite-off.jpg` |
| 4 | 关闭返回，详情页收藏态同步 | ✅ 详情页从 `Not favorited` 变成 `Local Favorites` | `detail-synced.jpg` |
| 5 | 换源 | ✅ 打开「搜 `Re:Commended` · E-Hentai」结果页（E/N/H/漫/哔 chips） | `switch-source.jpg` |
| 6 | 分享 | ✅ 系统分享面板，带当前页缩略图与画廊 URL | `share-sheet.jpg` |
| 7 | 详情 | ✅ 打开该书详情页（显示 Local Favorites） | `detail-synced.jpg` 同页 |
| 8 | 下载 | ✅ `DOWNLOADS` 写入 `eh|4396534`，`DownloadService` 启动（19:45:11 FGS 日志） | logcat |
| 9 | 返回键先收条，不退阅读器 | ✅ 第一次 BACK 后只剩阅读器，第二次才退出 | — |
| 10 | 点画面收起 | ✅ 条消失，页面不翻 | — |
| 11 | 本页操作入口 | ✅ 打开原来的保存/复制/重试/看原图面板 | — |

图标顺序（`uiautomator dump`，x 坐标递增）：

```
content-desc="Favourite"   bounds="[150,2043][302,2189]"
content-desc="Download"    bounds="[307,2043][459,2189]"
content-desc="Share"       bounds="[464,2043][616,2189]"
content-desc="Switch"      bounds="[621,2043][773,2189]"
content-desc="Details"     bounds="[778,2043][930,2189]"
```

harness 状态行（`adb shell am broadcast -a moe.tarsin.ehviewer.pro.READER_HARNESS -e steps "state"`）：

```
STATE chapter=0/0 title=- screen=1/8 atEnd=false appBar=false countdown=0ms fired=false
      reason=设置已关 mode=RIGHT_TO_LEFT savedPage=1 brightness=-
      quickBar=visible:favorite:on:sel,download:on,share:on,switch_source:on,detail:on
```

点收藏后同一行变成 `favorite:on`（不带 `:sel`），再点一次恢复 `:sel`——状态是从
`FavouriteStatusRouter` 读的，不是本地打点。

复现（换机器时）：

```bash
# 1) 建独立 AVD（不想动别人的机位时）
avdmanager create avd -n quickbar -k "system-images;android-34;google_apis;x86_64" -d pixel_6
# 2) 启动（宿主有代理时带上）
emulator -avd quickbar -port 5562 -no-snapshot-load -no-audio -no-boot-anim -no-window \
         -http-proxy http://127.0.0.1:7890
# 3) 装包（debug 包名 com.nmft.hentaiworld.app.debug）
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
# 4) 进去之后：登录页点 Guest mode → 首页点一本 → Read → 长按页面
adb shell input swipe 540 1200 540 1200 900
```

> 备查：5560 上的 `shubook` 里存的是一批下载/历史数据；这轮没动它。5562 是临时机，
> 用完可以 `rm -rf /d/dev/android-avd/quickbar.avd /d/dev/android-avd/quickbar.ini`。
