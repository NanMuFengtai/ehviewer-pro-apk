# iOS 双页贴中线（TwoPageGlue）

状态：**已完成**（2026-12-08）。core `TwoPageGlueTest` 13 条全过；iOS 冒烟 76 条路由全绿，
贴中线前后各一张实拍并按像素量过，见 §4。

iOS 原来一屏两页是 `Row` + `Modifier.weight(1f)` + 各自 `ContentScale.Fit`：两页**各占一半**，
比例不一样时就一高一矮，中间还会留缝。这轮换成 Android 那套贴中线：两页**等高**、
宽度按各自宽高比、横向拼起来整块居中。

几何计算一行没在 iOS 重写，直接用 core 的 `com.ehviewer.core.reader.TwoPageGlue`——
和 Android 的 `TwoPageViewer.TwoPageSpread` 是同一份判据。

---

## 1. 规则（core，两端共用）

```
贴中线（Glued）：
  total  = aspect1 + aspect2
  height = min(viewportHeight, viewportWidth / total)   ← 整块同时塞进屏宽和屏高
  slotN  = height * aspectN                             ← 两页等高，宽度按比例
  整块居中

回退（HalfAndHalf）：各占半屏、各自 Fit 居中
```

回退条件（`TwoPageGlue.compute` 里的，不是 iOS 自己加的）：

| 情况 | 结果 |
| --- | --- |
| 一屏不是正好两页（封面、末屏单张） | 回退（单张本来就整屏 Fit） |
| 视口尺寸无效 | 回退 |
| 有一页拿不到尺寸 | 回退（还没解码完） |
| 宽高比 ≤ 0.05 或 ≥ 20（脏数据、极长条） | 回退 |
| 有一页被挤到不足屏宽 **28%**（`MIN_SLOT_FRACTION`） | 回退（否则那页成细条） |

**28% 这条决定了实拍选图。** 在 iPhone 竖屏（1206 px 宽、阅读区约 2100 px 高）上算一下：

| 一对 | 比例 | 等高一算窄页占屏宽 | 结果 |
| --- | --- | --- | --- |
| 1080×1520 + 1080×700 | 0.7105 / 1.5428 | 31.5% | **贴住**（高 535，两页 380 / 826） |
| 1080×1520 + 1080×508 | 0.7105 / 2.126 | 25.1% | **回退** |

所以码匠举例的 1080×508 那一对在这块视口里按规则就该回退（Android 同一条规则），
实拍用了 1080×700 那对做「贴住」的证据，508 那对单独留一条**回退**证据——
两条都拍，证明规则不是「一律贴」也不是「一律不贴」。

---

## 2. iOS 侧改了什么

| 文件 | 改动 |
| --- | --- |
| `shared/.../ui/TwoPageReader.kt` | `Row(weight)` → `BoxWithConstraints` + `TwoPageGlue.compute`；`Glued` 时整块按算出的尺寸居中，槽宽用 `weight(slot.width)`（不是各自算 dp，避免取整后留 1px 缝） |
| `shared/.../ui/ReaderPages.kt` / `ReaderPageStates.kt` | `onDecoded: () -> Unit` → `onDecoded: (宽, 高) -> Unit`：三种页面（本地文件 / E 站解析 / 直链）都把**解码出来的**尺寸报上来 |
| `shared/.../ui/ReaderScreen.kt` | 新增 `twoPageGlue: Boolean = true`（正式包不暴露，只给冒烟拍「贴之前」的对照图）；审计日志加 `glue=` |
| `core/.../reader/TwoPageGlue.kt` | 新增 `aspectOf(宽, 高): Float?`——尺寸 → 比例，脏值返回 null |
| `tools/measure-glue.py` | 把截图转 bmp 后按像素量：两页 bbox、高度差、间隙、顶底对齐、整块中心相对屏幕中心 |
| `.github/workflows/ios-hitomi-smoke.yml` | 生成三张纯色 PNG 夹具 + 三条路由 + 每张截图都量 |

### 2.1 尺寸必须来自解码，不能取清单

`PageRef` 里有 `width/height`，但那是下载/详情阶段记的——转码、重下、或者老清单没这俩字段时
和真实图片对不上。贴中线只要比例错一点就是一条缝，所以这轮统一从**解码结果**取：

```
LocalPageImage / ReaderNetImage 的 onSuccess → state.painter.intrinsicSize → onDecoded(w, h)
        ↓
TwoPageReader 的 aspects: MutableMap<Int, Float>（key = 逻辑页号）
        ↓
TwoPageGlue.compute(w, h, listOf(aspects[i0], aspects[i1]))
```

冒烟夹具的 `PageRef.width/height` 特意留 `0`：如果哪天有人把尺寸又改成从清单取，
那三条贴中线路由会立刻退回半屏，`[glue] mode=half` 一目了然。

### 2.2 和缩放、coverAlone、RTL 的关系

- **缩放仍然作用于整屏**：`graphicsLayer` 挂在 `BoxWithConstraints`（铺满屏）上，贴中线只是
  屏内排版；缩放状态下两页一起放大、一起平移，不会出现「一页放大一页没放」；
- **coverAlone 开/关**：只影响 `pagesAt(screen)` 返回几页——两页时走贴中线，一页时走单张，
  贴中线代码根本不会被调用；
- **LTR / RTL**：`pagesAt` 已经按阅读顺序给出（反向时先读的在右），贴中线按这个顺序从左往右摆，
  和半屏布局共用同一份顺序，不需要额外反转；
- **条漫**：纵向模式 `pager` 恒为 null，走的是 `LazyColumn`，和贴中线无关。

### 2.3 日志

实测（run 48001824345，夹具那对 1080×1520 + 1080×700）：

```
[glue] screen=0 mode=half pages=[0, 1] aspects=null,null viewport=1206x1974 slots=
[glue] page 0 decoded 603x848 aspect=0.7111
[glue] page 1 decoded 603x390 aspect=1.5462
[glue] screen=0 mode=glued pages=[0, 1] aspects=0.7111,1.5462 viewport=1206x1974 slots=379x534,826x534
```

两点值得记：

- **解码尺寸是 603×848 而不是 1080×1520**：Coil 按控件尺寸降采样（省内存），但**比例不变**
  （603/848 = 0.7111 ≈ 1080/1520），贴中线只需要比例，所以够用；
- 前两行 `mode=half aspects=null` 是「还没解码完」的过渡帧：尺寸要等解码，这块必然是
  「先半屏、后贴住」，和 Android 一样。

回退时同一行停在 `mode=half ... slots=`（空）。只给**当前屏**打，相邻屏会被预载，打了分不清谁是谁。

---

## 3. 单测（core，两端同一份）

`TwoPageGlueTest` 13 条（本轮 +3）：

| 用例 | 判据 |
| --- | --- |
| `像素尺寸换算宽高比` | 1080×1520 → 0.7105、1080×700 → 1.5428、1080×508 → 2.126 |
| `尺寸无效时拿不到宽高比` | 0、负数、1×100000 这类都返回 null（走回退，不拿 NaN 去算） |
| `iPhone 视口下混比例对的能贴与回退` | 1206×2100 视口：1520+700 贴住（高 535、宽 380+826=1206）；1520+508 回退 |

这条「哪对能贴」是选实拍图的依据，写在测试里比写在一句注释里可靠。
本地 `./gradlew :core:common:testAndroidHostTest --tests '*TwoPageGlueTest*'` → 13 条全过。

---

## 4. 实拍与像素量

冒烟 [run 48001824345](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/48001824345)：**SUCCESS，75 分 33 秒**，
**`ALIVE=76 / GONE=0`**（原来 73 条，本轮 +3）。产物 `out/glue/`。

夹具是 workflow 写进 App 下载目录的三张纯色 PNG（红 1080×1520 / 绿 1080×700 / 蓝 1080×508），
`PageRef.width/height` 特意留 0——**尺寸只能来自解码**。截图再转成 bmp，用 `tools/measure-glue.py`
按像素量（颜色 → bbox → 高度差 / 间隙 / 顶底对齐 / 整块中心）：

```
# 贴中线之前（reader-glue-off，同一对图）
MEASURE reader-glue-off page=A x0=0   x1=602  y0=941  y1=1788 w=603 h=848
MEASURE reader-glue-off page=B x0=603 x1=1205 y0=1170 y1=1559 w=603 h=390
MEASURE reader-glue-off verdict=HALF left=A right=B gap=0 height_diff=458 top_diff=229 bottom_diff=229

# 贴中线之后（reader-glue）
MEASURE reader-glue page=A x0=0   x1=379  y0=1098 y1=1632 w=380 h=535
MEASURE reader-glue page=B x0=380 x1=1205 y0=1098 y1=1632 w=826 h=535
MEASURE reader-glue verdict=GLUED left=A right=B gap=0 height_diff=0 top_diff=0 bottom_diff=0 mid_off=-0.5

# 按规则该回退的那对（reader-glue-fallback：1080×1520 + 1080×508）
MEASURE reader-glue-fallback page=C x0=603 x1=1205 y0=1224 y1=1506 w=603 h=283
MEASURE reader-glue-fallback verdict=HALF left=A right=C gap=0 height_diff=565 top_diff=283 bottom_diff=282
```

| 判据 | 贴中线之前 | 贴中线之后 |
| --- | --- | --- |
| 两页高度 | 848 / 390（差 **458**） | 535 / 535（差 **0**） |
| 顶边对齐 | 差 229（矮的那页居中飘着） | 差 **0** |
| 底边对齐 | 差 229 | 差 **0** |
| 中间有没有缝 | 无（两页各自铺满半屏宽） | 无（380 + 826 = 1206） |
| 整块中心 vs 屏心 | 602.5 / 603 | 602.5 / 603（差 0.5 px） |

![贴中线之前：红 603×848、绿 603×390，绿的居中飘着，一高一矮差 458 px](D:/dev/EhViewerPro-ios/out/glue/reader-glue-off.png)
![贴中线之后：红 380×535、绿 826×535，顶底齐平、中间无缝](D:/dev/EhViewerPro-ios/out/glue/reader-glue.png)

第三张是「按规则该回退」的证据：

![回退：1080×508 那页只剩屏宽 25%，按 28% 下限退回各占半屏](D:/dev/EhViewerPro-ios/out/glue/reader-glue-fallback.png)

### 4.1 一个 CI 自己的坑（如实记）

第一版在 CI 里是这么量的：`sips -s format bmp` 转格式 → python 解析。结果三张全部
`MEASURE ...: 解析失败`，根因是 **macOS 的 sips 写的是 BI_BITFIELDS（compression=3）的 32 位 BMP**，
而工具只认 compression=0。已支持（按掩码取值），并用合成的同格式 BMP 验过
（`MEASURE sips-style verdict=GLUED gap=0 height_diff=0`）。

上面那三张的**数字是用修好的工具、在本地对同一次 CI 的截图量的**（PNG → 24 位 BMP 同样走这条路），
不是「换个地方拍的」。下一轮冒烟起，CI 会自己把 `MEASURE` 打进日志。

### 4.2 同一次 run 里的其它贴中线行为

- `hitomi-read-2page` / `-again` / `-rtl`：日志里能看到 `mode=glued ... slots=689x516,516x516`（真实 hitomi 页）
  和反向下 `pages=[2, 1]` 的贴中线（先读的页在右），三条路由都正常出图；
- `reader-zoom-2page`：一屏两页贴住之后双击放大，整屏一起缩放（`graphicsLayer` 在外层），
  和第二轮的行为一致；
- 拿不到尺寸时（例如 hitomi 那种首帧）会先 `mode=half`，解码完再 `mode=glued`——日志里成对出现。

---

## 5. 已知限制

- **贴中线不判断「两页是不是跨页」**：hitomi 这种把跨页图拆成两张的源，贴起来中间那条也会对齐，
  但视觉上仍是两张——真要还原跨页得让源告诉哪两页是一对，现在没有这个信息；
- **只有两页一屏时生效**：封面、末屏单页按原样整屏 Fit；
- **窄屏（或横屏 iPad）上更容易回退**：28% 的阈值是按屏宽算的，屏越窄、两页越不同比例，
  越容易退到半屏；
- 转场瞬间（第二页还没解码完）会先按半屏画一次，解码完成再贴过去——和 Android 一样，
  因为尺寸只有解码后才知道。
