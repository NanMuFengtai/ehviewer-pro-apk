# 六个详情页：顶部留白与排版统一（2026-12-12）

用户原话：「有些进到简介页里面，那个文字顶到最上面格子上了，手机是全面屏，你上面要留一行」「所有的简介页你全要统一，不要每个风格都不一样」「你自己看看最初始的 E 站是怎么做的」。

## 1. 结论先说

- 六个详情页里 **hitomi 和绅士漫画根本没有顶栏**，内容直接从状态栏下面开始——这就是「文字顶到最上面」的页面。
- 其余四页有 `TopAppBar`（状态栏 inset 由 Material3 处理），但**封面宽度、左右留白、标题间距、按钮顺序各写各的**。
- 现在：新增公共顶栏 `DetailTopBar` 与一套排版常量 `DetailStyle`，hitomi / 绅士漫画补上顶栏，五页换用公共组件，剩余差异收进常量。

## 2. 公共组件

`app/src/main/kotlin/com/hippo/ehviewer/ui/screen/detail/DetailChrome.kt`

```kotlin
@Composable
fun DetailTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {})
```

- 用 `TopAppBar`，状态栏 inset 由 M3 默认 `windowInsets` 负责；返回键固定在左上角。
- 为什么 `onBack` 是参数而不是复用 `NavigationIcon()`：那个函数是 `context(navigator: DestinationsNavigator)` 的 context receiver，
  放进公共组件里没有上下文，编译期就报 `No context argument`。显式传回调最省事，也不把导航依赖带进 UI 组件。

排版常量（`DetailStyle`）：

| 常量 | 值 | 说明 |
| --- | --- | --- |
| `horizontal` | 16.dp | 左右留白 |
| `top` | 8.dp | 顶栏下第一块内容的上留白（顶栏自己带状态栏） |
| `coverWidth` | 116.dp | 封面宽度（E 站与 hitomi / 禁漫原本就是 116） |
| `coverGap` | 14.dp | 封面与标题列间距 |
| `blockGap` | 10.dp | 正文/标签块之间 |
| `bottom` | 24.dp | 底部留白 |

## 3. 逐页差异与改法

| 页面 | 改前 | 改后 |
| --- | --- | --- |
| E 站 `GalleryDetailScreen` | `MediumFlexibleTopAppBar`（大标题随滚动收起），状态栏 inset 正常 | **作为基准，不动** |
| nhentai `NhentaiDetailScreen` | 有 `TopAppBar`；左右 12dp | 换 `DetailTopBar`；左右 16dp（`DetailContentPadding`） |
| 禁漫 `JmDetailScreen` | 有 `TopAppBar`；内边距 16/8 硬编码 | 换 `DetailTopBar`；用 `DetailContentPadding` |
| 哔咔 `PicacgDetailScreen` | 有 `TopAppBar`；封面 140dp；标题行 `padding(16.dp)`；按钮 **阅读在左、下载在右** | 换 `DetailTopBar(title="哔咔")`（收藏 action 保留）；封面 116dp；标题行 `padding(horizontal=16, vertical=8)`；按钮改成 **下载在左、阅读在右** |
| hitomi `HitomiDetailScreen` | **没有顶栏、没有 Scaffold**，`LazyColumn` 的 `top=8dp` 直接从状态栏开始 | 套 `Scaffold(topBar = DetailTopBar(...))`，正文进 `Box(Modifier.padding(padding))`；`DetailContentPadding` + `blockGap` |
| 绅士漫画 `HtmangaDetailScreen` | **没有顶栏、没有 Scaffold**，`Column.verticalScroll` 直接顶到状态栏 | 套 `Scaffold + DetailTopBar`；`detailContentPadding()`；封面 140→116；封面间距 16→14 |

按钮行口径（下载 / 收藏 / 阅读，阅读在最右）现在五页一致：nhentai 与 hitomi 本来就对，哔咔这轮调过来了；绅士漫画只有「下载 / 开始阅读」两枚，阅读在右，符合。

## 4. 截图（顶部 480px）

`docs/screenshots/detail-uniform/`

| 文件 | 页面 |
| --- | --- |
| `top-eh.png` | E 站（基准） |
| `top-nhentai.png` | nhentai |
| `top-hitomi.png` | hitomi（**本轮从无顶栏改成有顶栏**） |
| `top-htmanga.png` | 绅士漫画（**同上**） |
| `top-jm.png` | 禁漫 |

原始整屏截图在 `out/detail-shots/`（不提交，体积大）。

## 5. 验证过程与实情

- 设备：`emulator-5560`（AVD `shubook`）。原来的 5560 掉了，我把它重新起起来（软件渲染 `-gpu swiftshader_indirect -no-window`）；
  5554/5558/5562 是别人的机位，没动。
- 五页逐页点进详情截图，每页截完按一次返回都回到列表、App 没退出。
- **哔咔没截到**：这台设备没登录哔咔，列表页直接是「哔咔需要登录」，进不去详情。
  它的改动只有封面宽度、标题行 padding、按钮顺序和换公共顶栏，代码路径与其余五页相同，等有登录态的机位补一张。
- 禁漫第一次切过去列表一直转圈，等了 12 秒才出来——是网络慢，不是页面问题。

## 6. 还没统一的地方（照实说）

1. **E 站顶栏是大标题 `MediumFlexibleTopAppBar`**，其余五页是普通 `TopAppBar`。它是用户点名的基准，也是原版观感，所以保留；
   要让六页完全一样得把 E 站换成普通顶栏，那是设计取舍，等皮匠定。
2. **正文内部**（评分块、评论、章节列表）仍是各页各自的实现，这轮只统一了「顶部留白 + 封面/标题/按钮行」这一层；
   继续往下统一要一页一页改结构，建议单独一轮。
3. 底部导航条 inset 各页靠 `contentPadding.bottom = 24.dp` 顶着，没有统一用 `WindowInsets.navigationBars`。
