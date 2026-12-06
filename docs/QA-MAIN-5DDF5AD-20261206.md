# main 5ddf5ad 复验：收藏按钮仍点不中（根因上移）/ 冲突 A+C 未跑（2026-12-06）

对应 main `5ddf5ad`（收藏按钮去横滚、多源下载 M1、iOS 收藏、冲突 A+C、picacg 下载计划）。

## 环境

| 项 | 值 |
| --- | --- |
| 设备 | `emulator-5554`（AVD `qa-20261206`，android-34 google_apis x86_64，1080x2400） |
| 包 | `moe.tarsin.ehviewer.pro.debug` / **180320** / 1.15.256-SNAPSHOT |

构建注：第一次 `dev-build.ps1` 偶发失败（无 BUILD SUCCESSFUL、APK 未更新），原样重跑一次 54s 成功——与渔夫报过的 rustc 偶发崩溃同类，不是代码问题。

## 一、CI

`run 47638573662`（5ddf5ad）—— 见汇报时结论。

## 二、收藏按钮：FlowRow 改了，但仍然点不中（根因不在 horizontalScroll）

### 现象

E 站详情（Gunepagu2026 / 16 页）：

| 操作 | 结果 |
| --- | --- |
| 点 CheckBox `[200,1199][326,1324]` 中心 `(263,1261)` | 无反应（「未收藏」不变） |
| 同排四个点 `(263,1210)` / `(263,1310)` / `(300,1261)` / `(220,1261)` | 全部无反应 |
| logcat（`logcat -c` 后点一次） | **App 一条日志都没有**（连 Toast/异常/网络请求都没有） |
| 点「阅读」`(789,1093)` | 正常进阅读器 `1/16` → **输入通道正常** |
| 上一轮（horizontalScroll 版本） | 同样点不动 |

`horizontalScroll` 已按建议改成 `FlowRow`（`GalleryDetailContent.kt:513`，注释也写了原因），
但点击仍然不触发任何逻辑——**说明上轮把根因归到横滚容器不完整**。

### 新的怀疑点：`FilledIconButton` 家族 + `shapes` API

- 这一排四个按钮：收藏 = `FilledTertiaryIconToggleButton`、相似/压缩包/种子 = `EhIconButton`（内部 `FilledTertiaryIconButton`），
  全部点不动。
- 同页能点的「下载/阅读」是 `FilledTonalButton`（普通按钮）。
- `core/ui/.../component/Button.kt`：

```kotlin
fun FilledTertiaryIconButton(...) = FilledIconButton(
    shapes = IconButtonDefaults.shapes(),            // Material3 新 shapes API
    ...
)
fun FilledTertiaryIconToggleButton(...) = FilledTonalIconToggleButton(
    shapes = IconButtonDefaults.toggleableShapes(),  // 同上
    ...
)
```

结论：**点击失效的边界正好卡在「带 `shapes` 参数的 IconButton 家族」上**，
与横滚容器无关。可能是该 Material3 版本 `IconButtonShapes` 实现里没给按钮加
`minimumInteractiveComponentSize` / 尺寸约束，导致 hit 区域异常（语义树有 bounds，但指针不命中）。

### 建议

1. 先做一个最小验证：把收藏按钮临时换成普通 `IconButton`/`FilledTonalButton`（不带 `shapes`），装到同一台设备点一次。
   如果好了，就是 `shapes` 这条路径的问题。
2. 或者给 `FilledIconButton` 家族显式 `Modifier.size(40.dp).minimumInteractiveComponentSize()` 再试。
3. 顺带确认 Material3 版本（`gradle/libs.versions.toml`）是不是 alpha——`IconButtonShapes` 是较新的 API。

## 三、冲突 A+C：没跑（时间与设备条件不足）

要验「造冲突 → 保留本地 → 再同步 → 冲突待处理 0 / 已处理 1 → 改远端 seq 重现」，需要：
本地 WebDAV 服务 + `adb reverse` + 设置页填 URL/账号/密码 + 至少三次同步。

本轮时间全花在收窄收藏按钮的根因上（多次重启模拟器、网格扫描、键盘焦点尝试），
没有余量再走完这条；不把「代码有、单测绿」当设备通过，按未验记录。

（另：上一轮在 5558 上拿到过 A+C **之前**的「造冲突→点处理→Toast」实录，新版「再同步不再出现」仍未取证。）

## 四、版本

`180320` / 1.15.256-SNAPSHOT（≥ 180307 ✅）。

## 证据

`qa-evidence/fav-flowrow.png`（FlowRow 版本详情页）、`fav-estation.png` / `fav-menu2.png`（上轮同现象）。
