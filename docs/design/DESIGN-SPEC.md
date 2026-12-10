# HentaiWorld 设计规范 v1.0

> 落地用规范，不是提案。每条都给 Compose 变量名 + 值 + 替换现有哪个常量。
> 品牌：HentaiWorld / `com.nmft.hentaiworld.app`；logo `brand/hentaiworld-logo-1254.jpg`。
> 写完日期 2026-12-10。作者：皮匠。实现：码匠。
> 一句话原则：**品牌粉只做交互，站点色只做身份，其余全是中性灰。** 三者在任何界面上都不许越界。

---

## 0. 落地位置

新建一个文件，其余全部引用它，不许再往代码里散落 `Color(0xFF...)`：

```
app/src/main/kotlin/com/hippo/ehviewer/ui/theme/HwTokens.kt
```

四个对象：`HwColors` / `HwType` / `HwSpace` / `HwMotion`。
`ui/theme/Theme.kt` 的 `EhTheme` 把 `HwColors.lightScheme / darkScheme` 接进 `MaterialTheme`；
`ui/main/SiteAccent.kt` 升级为 6 色 + `onColor(site)`。

第一阶段只加文件、只改调用点，不改任何业务逻辑，可单独一个提交回滚。

---

## 1. 色板

### 1.1 品牌色（从 logo 实测取样）

| 令牌 | 值 | 用途 |
|---|---|---|
| `HwColors.Brand` | `#F986B1` | 品牌粉。开关选中、进度、链接、选中态指示、Logo 底 |
| `HwColors.BrandPressed` | `#E0709B` | 品牌粉按下（不用透明度叠，直接换色） |
| `HwColors.BrandInk` | `#B23B68` | **浅色主题下当正文级强调色**（粉在浅底上做字只有 2.34:1，不能用） |
| `HwColors.OnBrand` | `#23101A` | 粉底上的字/图标。**永远深色，禁用白字**（白字 2.34:1） |
| `HwColors.Shark` | `#6D83AC` | 鲨鱼蓝。只用于插画类装饰、关于页，不进控件 |
| `HwColors.CatFur` | `#FBF5F5` | 浅色底基色 |
| `HwColors.EyeInk` | `#553A3F` | 装饰深棕（眼）。比码匠给的 `#3A2820` 浅，实测取色为准 |

### 1.2 中性色 —— 浅色

| 令牌 | 值 | 对比度（对 `#FBF5F5`） | 用途 |
|---|---|---|---|
| `HwColors.Light.Bg` | `#FBF5F5` | — | 窗口底 |
| `Light.Surface` | `#FFFFFF` | — | 卡片、抽屉、弹层 |
| `Light.SurfaceVariant` | `#F2E9EB` | — | 输入框底、胶囊槽底、分组块 |
| `Light.SurfacePressed` | `#EDE2E5` | — | 列表行按下（换色，不加遮罩） |
| `Light.Text` | `#241A1E` | 15.69 | 标题正文 |
| `Light.TextSecondary` | `#6B5C62` | 5.85 | 副标题、状态 |
| `Light.TextTertiary` | `#9A8A91` | 3.04 | 占位、禁用、时间戳 |
| `Light.Outline` | `#E6DCDE` | 1.25 | 分割线（1dp 内缩线） |
| `Light.OutlineStrong` | `#C9BBC0` | 1.6 | 输入框描边、卡片边界 |
| `Light.Danger` | `#B3372F` | 6.1 | 失效、错误、退出登录 |

### 1.3 中性色 —— 深色

| 令牌 | 值 | 对比度（对 `#121114`） | 用途 |
|---|---|---|---|
| `HwColors.Dark.Bg` | `#121114` | — | 窗口底（纯黑只在 AMOLED 开关打开时启用） |
| `Dark.Surface` | `#1A181C` | — | 卡片 |
| `Dark.SurfaceVariant` | `#221F24` | — | 输入框底、胶囊槽底 |
| `Dark.SurfaceHigh` | `#2A262C` | — | 弹层、Sheet、悬浮条 |
| `Dark.SurfacePressed` | `#2E2A30` | — | 按下 |
| `Dark.Text` | `#F5F1F3` | 16.81 | 标题正文 |
| `Dark.TextSecondary` | `#B9B2B8` | 9.07 | 副标题 |
| `Dark.TextTertiary` | `#837B84` | 4.6 | 占位、禁用 |
| `Dark.Outline` | `#343038` | 1.5 | 分割线 |
| `Dark.OutlineStrong` | `#4A444C` | 2.1 | 描边 |
| `Dark.Danger` | `#F2786C` | 8.9 | 失效、错误 |

### 1.4 站点色（身份色，永不用于按钮）

现状 `SiteAccent` 有 6 色，但 hitomi `#E0526E` 与 nhentai `#E0678A` 在 44dp 胶囊里 ΔRGB≈(20,21,28)，肉眼几乎分不开；下面按「六个色相各自站住一角」重排。浅色态是深色态的降明度版，保证在 `#FBF5F5` 上 4.5:1 以上。

| 站 | 深色态色块 | 浅色态文字/描边 | 色块上的字 `onColor` |
|---|---|---|---|
| E 站 | `#E39A3B` | `#9A5F10` | `#2A1A05` |
| nhentai | `#E0678A` | `#B23359` | `#2A0A14` |
| hitomi | `#4E9FB8` | `#2C7A8F` | `#06181D` |
| 绅士漫画 | `#4FA97E` | `#2F7D57` | `#04180F` |
| 哔咔 | `#C25FB8` | `#96379A` | `#20051D` |
| 禁漫 | `#7E6BD6` | `#5B49A8` | `#0B0722` |

改动：`SiteAccent` 的 `EH / NHENTAI / JM` 值不变，`HITOMI` `#E0526E`→`#4E9FB8`、`HTMANGA` `#3F9E8D`→`#4FA97E`、`PICACG` `#5B9BD5`→`#C25FB8`，并加 `onColor(site: Int): Color`。

**硬规则**
- 站点色只出现在：胶囊指示块、3dp 竖条、字母/色块底、抽屉当前项底、来源眉标。
- 按钮、开关、进度条一律品牌粉。绝不出现「nhentai 的玫红按钮」——用户会把它当品牌色。
- 站点色上**不放白字**，一律用上表的 `onColor`（白字在 `#E39A3B` 上只有 2.0:1，等于看不见）。

### 1.5 接入 ColorScheme

```kotlin
// Theme.kt
private val HwLightScheme = lightColorScheme(
    primary = HwColors.BrandInk,          // #B23B68，5.63:1
    onPrimary = Color.White,
    primaryContainer = HwColors.Brand,    // #F986B1
    onPrimaryContainer = HwColors.OnBrand,
    background = HwColors.Light.Bg,
    onBackground = HwColors.Light.Text,
    surface = HwColors.Light.Surface,
    onSurface = HwColors.Light.Text,
    surfaceVariant = HwColors.Light.SurfaceVariant,
    onSurfaceVariant = HwColors.Light.TextSecondary,
    outline = HwColors.Light.OutlineStrong,
    error = HwColors.Light.Danger,
)

private val HwDarkScheme = darkColorScheme(
    primary = HwColors.Brand,             // #F986B1，8.04:1
    onPrimary = HwColors.OnBrand,         // #23101A，7.73:1
    primaryContainer = HwColors.Brand,
    onPrimaryContainer = HwColors.OnBrand,
    background = HwColors.Dark.Bg,
    onBackground = HwColors.Dark.Text,
    surface = HwColors.Dark.Surface,
    onSurface = HwColors.Dark.Text,
    surfaceVariant = HwColors.Dark.SurfaceVariant,
    onSurfaceVariant = HwColors.Dark.TextSecondary,
    outline = HwColors.Dark.OutlineStrong,
    error = HwColors.Dark.Danger,
)
```

现状 `ui/theme/Theme.kt:43-66` 是「动态取色优先、失败才回落」，品牌色完全没进 ColorScheme，用户手机壁纸是什么色 App 就是什么色。改成：

- **默认走 `HwLightScheme / HwDarkScheme`（品牌分支）**；
- `Settings.dynamicColor`（新增，默认 **false**）打开时才走 `dynamicLightColorScheme(context)`，并保留 `amoled` 处理；
- 关于页显示当前是否使用品牌配色。

> 需要码匠确认：新增开关是否进「外观」组（我按进「外观」写的）。这是唯一一处碰 `Settings` 的地方，其余全部是纯 UI。

---

## 2. 字号阶梯（8 档，不许再加第 9 档）

覆盖 `Typography`，进 `HwType`。单位 sp / 行高 sp / 字重 / 字距。

| 令牌 | 字号 | 行高 | 字重 | 字距 | 用在哪 |
|---|---|---|---|---|---|
| `HwType.Display` | 30 | 38 | SemiBold | -0.2 | 详情页标题、空态大字 |
| `HwType.Headline` | 22 | 30 | SemiBold | -0.1 | 页面大标题、抽屉站点名 |
| `HwType.Title` | 18 | 26 | Medium | 0 | 卡片标题、设置分组标题 |
| `HwType.Subtitle` | 16 | 24 | Medium | 0.1 | 列表行主文、按钮字 |
| `HwType.Body` | 16 | 24 | Normal | 0.1 | 正文、简介 |
| `HwType.BodySmall` | 14 | 20 | Normal | 0.1 | 副标题、状态、标签 |
| `HwType.Label` | 12 | 16 | Medium | 0.3 | 胶囊字母外的小标、计数、角标 |
| `HwType.Caption` | 11 | 15 | Normal | 0.2 | 时间戳、页脚、免责说明 |

替换关系：现有各处 `MaterialTheme.typography.titleMedium`（如 `SiteSwitcher.kt:142` 的胶囊字母）→ `HwType.Label`；`bodyLarge`（`PreferenceWidgets.kt:88` 的 RollingNumber）→ `HwType.Subtitle`。

字数限制（列表类文案，超了就截断，不许换行挤高度）：标题 1 行、副标题 1 行 `Ellipsis`；详情简介 4 行后折叠。

---

## 3. 间距 / 圆角 / 尺寸

### 3.1 间距（4 基准，8 档）

| 令牌 | 值 | 用途 |
|---|---|---|
| `HwSpace.xxs` | 2dp | 图标与角标内距 |
| `HwSpace.xs` | 4dp | 紧邻元素（胶囊内边距 4 保留） |
| `HwSpace.s` | 8dp | 图标与文字 |
| `HwSpace.m` | 12dp | 列表项之间、卡片内距（= `gallery_list_interval`） |
| `HwSpace.l` | 16dp | 页边距（= `keyline_margin`）、分组之间 |
| `HwSpace.xl` | 20dp | 抽屉左右内距（现状已是 20） |
| `HwSpace.xxl` | 24dp | 区块之间 |
| `HwSpace.xxxl` | 32dp | 空态上下留白 |

现有取值已经是这套（`dimens.xml:22` 16dp、`:27` 12dp），不推翻，只统一命名。

### 3.2 圆角

| 令牌 | 值 | 用途 |
|---|---|---|
| `HwRadius.xs` | 6dp | 小角标、缩略图角 |
| `HwRadius.s` | 8dp | 缩略图、输入框 |
| `HwRadius.m` | 12dp | 卡片内小元素、站点色块 |
| `HwRadius.l` | 16dp | 卡片、列表大项、对话框 |
| `HwRadius.xl` | 20dp | 底部 Sheet 上圆角 |
| `HwRadius.full` | 999dp | 胶囊、头像、开关 |

### 3.3 尺寸

| 项 | 值 | 备注 |
|---|---|---|
| 图标 | 16 / 20 / 24dp | 线性图标，描边 1.75dp，圆头圆角 |
| 列表行高 | 56dp / 两行 72dp | 设置项固定 56dp |
| 账号行 | 72dp | 色块 36×36 + 两行文字 + trailing |
| 胶囊槽高 | 44dp | 现状保持，内边距 4dp |
| 胶囊字母 | 15sp / `Label` | 六段后每段可用宽度变小，字号不能超 15 |
| 底部主按钮 | 高 48dp，圆角 `full`，左右 16dp | 右手边 |
| 缩略图 | 128×192dp | = `gallery_detail_thumb_*` |
| 分割线 | 1dp，左内缩 16dp（有图标时 16+24+8=48dp） | 用 `Outline`，不用半透明白 |

---

## 4. 动效

### 4.1 时长与曲线

曲线常量（`CubicBezierEasing`）：

```kotlin
val HwStandard  = CubicBezierEasing(0.2f, 0f, 0f, 1f)     // 默认：进快出稳
val HwDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f) // 入场、抽屉打开
val HwAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f) // 退场、抽屉关闭
```

| 场景 | 令牌 | 值 | 替换 |
|---|---|---|---|
| 按下反馈（底色变深） | `HwMotion.press` | 110ms / `HwStandard` | 新增 |
| 颜色过渡（站点色、字色） | `HwMotion.tint` | 180ms / `HwStandard` | `SiteSwitcher.kt:98` 380ms、`:137` 260ms |
| 页面进场 | `HwMotion.enter` | 220ms / `HwDecelerate` | `ui/Theme.kt:65`（时长留，曲线换） |
| 页面退场 | `HwMotion.exit` | 180ms → **160ms** / `HwAccelerate` | `ui/Theme.kt:66` |
| 进场淡入 | `HwMotion.fadeIn` | 160ms（原 200） | `ui/Theme.kt:67` |
| 退场淡出 | `HwMotion.fadeOut` | **120ms**（原 150） | `ui/Theme.kt:68` |
| 抽屉开合 | `HwMotion.drawer` | 260ms / `HwStandard` | 现状由库控制，改为显式 |
| 列表项进场 | `HwMotion.listItem` | 140ms + 20ms×index，index 上限 6 | 现状无，新增（只首屏，滚动不重复播） |
| 翻页 | `HwMotion.page` | 200ms / `HwStandard` | 阅读器 |
| 胶囊指示块滑动 | `HwMotion.capsule` | 200ms / `HwStandard`（tween，不是弹簧） | `SiteSwitcher.kt:79-84` |
| 切站点整体（抽屉等待） | `SITE_SWITCH_ANIMATION_MS` | **240L**（原 420L） | `SiteSwitcher.kt:37` |

### 4.2 位移量

- 页面进场：`width / 12`（原 `/8`，再收一点，够表达层级就行）
- 退场：`-width / 24`（原 `/16`，几乎只做淡出）
- 抽屉：纯位移，不带缩放
- 胶囊：只滑位，**去掉 1.12 拉伸**（`SiteSwitcher.kt:88-94` 整块删掉）

### 4.3 硬禁止（用户明说过，写进代码注释）

1. 切页不许有白色半透明叠层（`scrim`、`Color.White.copy(alpha=…)` 全禁）。
2. 不许有 ripple 残留：可点区域若已自带反馈，`indication = null`（`SiteSwitcher.kt:125-128` 的做法推广到胶囊、抽屉项、卡片）。
3. 不许交叉淡化两整页（两页同时半透明 = 重影）。做法：**进场页淡入 + 退场页快速淡出**，两段时长不重叠超过 80ms。
4. 不许按压缩放（`scale` 动画）、不许模糊背景。
5. 列表入场不超过 6 项，之后直接显示。

---

## 5. 组件状态表

「实际像素」列就是要看到的颜色，直接对着截图验。

### 5.1 主按钮（右手边）

| 状态 | 底色 | 文字 | 描边 |
|---|---|---|---|
| 默认 | `Brand` `#F986B1` | `OnBrand` `#23101A` | 无 |
| 按下 | `BrandPressed` `#E0709B`（110ms 换色，无缩放） | `OnBrand` | 无 |
| 禁用 | `Brand` × 30% 混 `Surface` | `OnBrand` × 40% | 无 |
| 加载 | 同默认 + 20dp 转圈（`OnBrand`），文字换成「处理中…」 | — | 无 |

### 5.2 次按钮（左手边）

| 状态 | 底色 | 文字 | 描边 |
|---|---|---|---|
| 默认 | 透明 | `TextSecondary` | 1dp `OutlineStrong` |
| 按下 | `SurfacePressed` | `Text` | 1dp `OutlineStrong` |
| 禁用 | 透明 | `TextTertiary` | 1dp `Outline` |

### 5.3 列表行（设置 / 账号 / 收藏）

| 状态 | 表现 |
|---|---|
| 默认 | 高 56/72dp，无底色 |
| 按下 | 整行 `SurfacePressed`，110ms，无 ripple |
| 选中/当前 | 左侧 3dp 站点色竖条 + 行底 6% 站点色 |
| 禁用 | 主文 `TextTertiary`，控件 40% |
| 危险（退出登录） | 文字 `Danger`，其余不变 |

### 5.4 站点胶囊（6 段）

| 状态 | 表现 |
|---|---|
| 槽 | `SurfaceVariant`，高 44dp，`full` 圆角 |
| 未选 | 字 `TextSecondary`，无底 |
| 选中 | 指示块站点色 + 字 `onColor`（深），滑 200ms |
| 按下 | 字变 `Text`，无 ripple、无缩放 |
| 切站中 | 指示块位移 + 站点色 `tint` 180ms；**抽屉等 240ms 再关** |

### 5.5 输入框

| 状态 | 描边 | 底色 |
|---|---|---|
| 默认 | 1dp `OutlineStrong` | `SurfaceVariant` |
| 聚焦 | 1.5dp `Brand` | `Surface` |
| 错误 | 1.5dp `Danger` + 下方 12sp `Danger` 提示 | `Surface` |
| 只读（Cookie 导出） | 1dp `Outline` | `SurfaceVariant`，可长按复制 |

### 5.6 开关 / 复选 / 单选

开启 `Brand`，关闭 `SurfaceVariant` + 1dp `OutlineStrong`；滑块永远 `#FFFFFF`（在 `Brand` 上够亮），开关动画 180ms。不许用系统默认紫。

### 5.7 标签 / Chip

| 类型 | 底 | 字 |
|---|---|---|
| 普通 | `SurfaceVariant` | `TextSecondary` |
| 已选中 | `Brand` 12% 混 `Surface` | `BrandInk`（深色主题用 `Brand`） |
| 站点标签 | 站点色 12% 混 `Surface` | 站点色（浅色态用降明度版） |

### 5.8 图片

占位 `SurfaceVariant` + 居中 24dp 图标（`TextTertiary`）；加载失败同占位 + 「重试」文字（`BrandInk`）；不加骨架屏闪动。

---

## 6. 空态 / 错误态 / 加载 —— 文案与规格

统一结构：图标 48dp（`TextTertiary`）→ 8dp → 主句 `HwType.Subtitle`（`Text`）→ 4dp → 补充句 `HwType.BodySmall`（`TextSecondary`）→ 16dp → 可选操作（主按钮右手边）。

| 场景 | 主句 | 补充句 | 操作 |
|---|---|---|---|
| 列表空 | 这里还空着 | 换个站点或分类看看 | 无 |
| 搜索无结果 | 没找到匹配的内容 | 试试少几个关键词 | 「清空条件」次按钮 |
| 网络失败 | 连接超时 | 检查网络后下拉重试 | 「重试」主按钮 |
| 登录失效 | 登录已失效 | 重新登录后会自动同步收藏 | 「重新登录」主按钮 |
| 未登录任何站点 | 还没有登录任何站点 | 登录后可同步收藏与阅读进度 | 「去登录」主按钮 |
| 收藏夹空 | 收藏夹是空的 | 看到喜欢的就收进来 | 无 |
| 下载空 | 还没有下载内容 | 详情页点下载即可离线看 | 无 |
| 权限缺失 | 没有存储权限 | 授权后才能保存图片 | 「去授权」主按钮 |

规则：主句不超过 8 字，不用感叹号，不出现「抱歉」「Oops」「出错啦」；错误态必须给出下一步动作，不许只有一句道歉。

加载态：列表用 3 条同高占位块（`SurfaceVariant`，圆角 `l`），不做循环闪光；超过 800ms 才显示加载指示，避免闪一下。

---

## 7. 布局与操作位置

- 页边距 16dp；卡片之间 12dp；分组之间 24dp。
- **主操作在右手边**：底部主按钮右下、行内 primary action 放行尾、对话框确认按钮在右。
- 次要操作在左手边：取消、返回、清空。
- 一手可达区（拇指）：屏幕下 1/3。高频操作（下一页、收藏、下载）不许放到顶部。
- 顶栏只放：返回 + 标题 + 至多 2 个图标动作；其余进溢出菜单。
- 抽屉宽 `windowWidth - 56dp`（现状保持），顶部胶囊，下面当前源的导航项，底部一行：账号 · 设置。

---

## 8. 深浅两套对照（验收用）

| 元素 | 浅色 | 深色 |
|---|---|---|
| 窗口底 | `#FBF5F5` | `#121114` |
| 卡片 | `#FFFFFF` | `#1A181C` |
| 正文 | `#241A1E` | `#F5F1F3` |
| 次级 | `#6B5C62` | `#B9B2B8` |
| 三级/占位 | `#9A8A91` | `#837B84` |
| 分割线 | `#E6DCDE` | `#343038` |
| 主按钮 | `#F986B1` + `#23101A` 字 | 同左 |
| 主色文字 | `#B23B68` | `#F986B1` |
| 危险 | `#B3372F` | `#F2786C` |

AMOLED 开关打开时只把 `Bg / Surface` 换成纯黑，其余不动。

---

## 9. 参数清单（给码匠直接抄）

```kotlin
object HwSpace { val xxs=2.dp; val xs=4.dp; val s=8.dp; val m=12.dp
                 val l=16.dp; val xl=20.dp; val xxl=24.dp; val xxxl=32.dp
                 val pageMargin=16.dp; val gutter=12.dp
                 val rowHeight=56.dp; val rowHeightTwoLine=72.dp }

object HwRadius { val xs=6.dp; val s=8.dp; val m=12.dp; val l=16.dp
                  val xl=20.dp; val full=999.dp }

object HwMotion {
    const val press=110; const val tint=180
    const val enter=220; const val exit=160; const val fadeIn=160; const val fadeOut=120
    const val drawer=260; const val capsule=200; const val page=200
    const val listItem=140; const val listStep=20; const val listMax=6
    val standard = CubicBezierEasing(0.2f,0f,0f,1f)
    val decelerate = CubicBezierEasing(0.05f,0.7f,0.1f,1f)
    val accelerate = CubicBezierEasing(0.3f,0f,0.8f,0.15f)
}
```

`SITE_SWITCH_ANIMATION_MS` 从 `420L` 改 `240L`（`SiteSwitcher.kt:37`）。

---

## 10. 怎么验

1. 深浅两套各截 4 张：设置首页、账号页、列表、详情。逐格对上 §8 的表。
2. 色值抽查用取色器，允许 ±2 的通道误差（Android 色彩空间转换）。
3. 动效用开发者选项「动画时长 1x」下录屏 30fps 慢放：页面转场 ≤ 220ms，胶囊 ≤ 200ms，抽屉 ≤ 260ms；转场帧里不许出现白色蒙层。
4. 对照组：`git revert` 只回 `HwTokens.kt` 接入那一提交，App 应回到旧配色且无崩溃——证明令牌层是可插拔的。
