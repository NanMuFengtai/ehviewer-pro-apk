# 抽屉定版规范（DRAWER-FINAL）

> 2026-12-12。依据用户原话：「左侧左滑出来的导航栏逻辑太过于混乱了……每个站点切换之后，左侧导航栏那个逻辑就很反人类」。根因一句话：**抽屉内容随源变化**——切到 E 站一组项、切到禁漫另一组项，人每切一次都要重新认一遍。
> 定版原则：**抽屉永远一个样，切源只影响内容页。**
> 落地文件：`ui/MainActivity.kt:615-742` 整体重写；`ui/MainActivity.kt:240-337` 六个 `navItems` 数组不再喂抽屉。
> 与 `IA-UNIFIED.md` 的关系：那份 §1.2「抽屉内源胶囊 + 展开列表」**作废**——用户 12-12 把切源明确划给内容页顶部标签条（见 `PAGER-SOURCES.md §3`）。其余（宽度、insets、三条入口、齿轮）继续有效。

---

## 1. 定版的全部内容

```
┌──────────────────────────────┐
│                              │  ← 顶部 16dp 留白，不放源胶囊、不放 logo 大图
│                              │
│   ♡   收藏                   │
│   ↺   历史                   │
│   ⤓   下载              (3)  │
│                              │
│                              │
│                              │
│   ⚙        ○                 │  ← 左下：齿轮（设置）、人像（账号）
└──────────────────────────────┘
```

抽屉里只有 **5 个可点目标**：收藏、历史、下载、设置、账号。此外什么都没有。

## 2. 三条主入口

| 项 | 值 |
|---|---|
| 顺序 | 收藏 / 历史 / 下载（固定，永不随源变化） |
| 行高 | 56dp；行间 2dp |
| 外边距 | 左右 12dp |
| 圆角 | 12dp |
| 图标 | 24dp：`Icons.Outlined.FavoriteBorder` / `Icons.Outlined.History` / `Icons.Outlined.FileDownload` |
| 图标与文字间距 | 16dp；内距 start 16dp |
| 文字 | 16sp / Medium / `onSurface` |
| 未选中 | 无底 |
| 选中 | 底 `surfaceVariant`（浅 `#F2E9EB` / 深 `#221F24`），图标与文字 `BrandInk`（浅 `#B23B68`）/ `Brand`（深 `#F986B1`） |
| 按压 | 底 `surfacePressed` 110ms；无 ripple、无缩放 |
| 下载徽标 | 仅下载行：右侧 8dp，12sp `onSurfaceVariant`，进行中数量；0 时不显示 |

三条都是**跨源合并视图**（`IA-UNIFIED.md §2`、`§3` 的列表行与 chip 行），不再有「E 站的收藏」「禁漫的收藏」之分。

## 3. 左下角两个圆钮

| 项 | 值 |
|---|---|
| 数量与顺序 | 左起：设置（齿轮）→ 账号（人像），间距 8dp |
| 尺寸 | 每个 40dp 圆，`Box(clip = CircleShape, background = surfaceVariant)` + 20dp 图标 `onSurfaceVariant` |
| 触控 | 外层 48dp（40dp 视觉 + 4dp padding），满足最小触控 |
| 位置 | `Spacer(weight(1f))` 之后，距左 16dp、距底 12dp（加 `navigationBarsPadding()`） |
| 图标 | 设置 `Icons.Default.Settings`；账号 `Icons.Outlined.Person` |
| 无障碍 | `contentDescription` = 「设置」「账号」；长按 500ms 出 tooltip |
| 禁止 | 不带文字、不做成列表行、不在六源数组里重复出现（现在每源各塞了一个「设置」，共 6 处，今晚全删） |

## 4. 宽度 / insets / 间距

| 屏幕宽 | 抽屉宽 | 右侧露出 |
|---|---|---|
| < 360dp | `windowWidth - 48dp` | 48dp |
| 360–410dp | 300dp | 余量 |
| ≥ 411dp | 320dp | 余量 |
| 平板（≥ 600dp） | 固定 320dp，不用 modal 全高（保持左抽屉） |

`ModalDrawerSheet` 参数（`MainActivity.kt:616-621`）：

```kotlin
ModalDrawerSheet(
    drawerState = navDrawerState,
    modifier = Modifier.width(320.dp).widthIn(max = windowWidth - 48.dp),
    drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
    windowInsets = WindowInsets.systemBars.only(
        WindowInsetsSides.Start + WindowInsetsSides.Top + WindowInsetsSides.Bottom
    ),
)
```

- **必须带 Top**：现在只有 `Start`（`MainActivity.kt:620`），顶部 0dp 时状态栏会吞掉点击区。
- 抽屉底 `surface`，**去掉站点色渐变**（`:631-637` 的 26%/42% 渐变删除）——抽屉不再表达「当前是哪个源」，泛色会让它看起来又跟源绑定了。
- 抽屉开合：`tween(260, CubicBezierEasing(0.2f,0f,0f,1f))`。

## 5. 切源时抽屉的表现

| 场景 | 表现 |
|---|---|
| 抽屉关着时切源（在内容页点顶部标签） | 抽屉完全不知道，没有任何重建 |
| 抽屉开着时 | 无法切源——抽屉里没有源切换控件，这是故意的：减少一个「切完还要重新认一遍」的入口 |
| 抽屉内容 | 与 `site` 无任何依赖：不再 `collectAsState(Settings.contentSource)`、不再 `SiteAccent.of(visualSite)`、不再 `navItemsOf(visualSite)` |
| 返回栈 | `lastNavIndex` 只记内容页，**设置与账号永不写入**（否则返回栈只剩一层，返回键直接退出——出过一次事故） |

判定「没重建」的方法：抽屉里每一项的 `key` 固定为字面量，切源前后 `Modifier.key` 不变、无重组闪烁、无颜色跳变。

## 6. 当前源显示在哪

| 位置 | 显示方式 |
|---|---|
| 内容页顶部标签条 | 六个 tab，选中项整块站点色底 + 深色字（`PAGER-SOURCES.md §3`）。这是唯一常驻的源指示 |
| 列表内容 | 行内 `SourceBadge` 标记来源 |
| 抽屉 | **不显示**当前源 |
| 搜索页 | 折叠态提示词带源名（「搜索当前源」），展开态底部「全部源 ✓」chip |

## 7. 迁移与清理

| 旧物 | 处理 |
|---|---|
| 顶部 `sadpanda_low_poly` 大图（`:643-648`） | 删除。旧品牌残留，且挤掉首屏导航项 |
| 6 段 `SiteSwitcher` 铺在抽屉里（`:649-669`） | 删除；`SiteSwitcher` 组件保留给其它角落，不再进抽屉 |
| `navItemsOf(...)` 驱动的主列表（`:708-738`） | 删除；抽屉只渲染 3 条固定入口 |
| 六个数组里的「设置」（`ehNavItems` 等，共 6 处） | 删除，只留左下齿轮 |
| 抽屉里的源内导航（分类、排行、订阅） | 移到该源页面内部（顶栏 tab 或正文首屏），不再进抽屉 |
| 旧深链 / 通知跳转 | 全部保留，不许 404 |

## 8. 验收点

1. 依次切到六个源，每次打开抽屉：五项内容、顺序、图标位置**完全相同**，无闪烁、无颜色跳变。
2. 抽屉里看不到任何源名、源色、源胶囊。
3. 抽屉顶部 16dp 内只有留白；无熊猫、无 logo。
4. 在设置页按返回 → 回到内容页（不退出 App）；在账号页同理。
5. 状态栏 + 手势条都在的设备上，齿轮和账号两个圆钮完整可见、可点（insets Top/Bottom 生效）。
6. 抽屉里搜一次「设置」字样：只有齿轮，列表里 0 处入口。
7. 360dp 宽设备上抽屉右侧至少露出 48dp 内容，且抽屉里文字不折行。
