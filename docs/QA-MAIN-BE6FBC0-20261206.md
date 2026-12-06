# main be6fbc0 复验：hitomi 进度 / 双页进度 / 绅士漫画 / picacg / WebDAV（2026-12-06）

对应 main `be6fbc0`（iOS 绅士漫画、picacg 收尾、双页进度修复、WebDAV/收藏 UI、hitomi 进度落库）。

## 环境

| 项 | 值 |
| --- | --- |
| 设备 | `emulator-5554`（AVD `qa-20261206`，android-34 google_apis x86_64，1080x2400） |
| 包 | `moe.tarsin.ehviewer.pro.debug` / **180284** / 1.15.220-SNAPSHOT |
| 阅读设置 | 双页（从右至左）、首页单独一屏开、点按自定义 12% |

## 一、CI

`run 47619440104`（be6fbc0）**success**，06:44:49 → 06:59:47，**约 15 分钟**，没有继续上涨。

## 二、hitomi 进度：仍然没落库（修复未生效）

**现象**：hitomi 18 页本（#4382756 Ruler's Heat）双页模式翻到 `8/18` → back → 等 15 秒 → 查库，
`PROGRESS` 表里**没有 `site=hitomi` 的任何行**（只有旧的 eh 行：4382389/4379923/1001/203）。

**根因**（代码位置）：

```kotlin
// HitomiPageLoader.kt
override fun saveReadProgress(index: Int) {
    val gid = galleryId.toLongOrNull() ?: return
    scope.launch { EhDB.putReadProgress(SiteKey.HITOMI, gid, index) }
}
```

```kotlin
// HitomiPageLoader.kt
suspend inline fun <T> useHitomiPageLoader(...): T = coroutineScope {
    ...
    block(HitomiPageLoader(this, detail, startPage))   // scope = coroutineScope 的作用域
}
```

`useHitomiPageLoader` 把 `coroutineScope` 当 scope 传给 loader。阅读器一关（`onDispose` → `saveProgress()`），
`block` 返回、`coroutineScope` 结束，`scope.launch` 的写库协程**同时被取消**，`putReadProgress` 来不及执行。

对比 E 站：`PageLoader.saveProgress()` 用的是文件级 `private val progressScope = CoroutineScope(Dispatchers.IO)`，
不随阅读器取消，所以 E 站能写成功（PROGRESS 里都是 eh 行）。

**修法建议**：
1. `HitomiPageLoader.saveReadProgress` 里用独立 scope（如 `CoroutineScope(Dispatchers.IO).launch`），或
2. 把 `PageLoader.kt` 的 `progressScope` 提到可复用位置（`internal`）给 hitomi 用，或
3. 让 `PageLoader.saveProgress()` 统一走它自己的 `progressScope` 写入（`saveReadProgress` 只算页号）。

证据：`qa-evidence/hp3.db` + `hp3.db-wal`（back 后等 15 秒再拉的表快照）。

## 三、双页进度（E 站）：通过

E 站 15 页本，双页模式：

| 步骤 | 页码 |
| --- | --- |
| 进阅读器（上次读到 8） | **8/15** ✅ |
| 点前进一次 | **10/15**（一屏 +2 页）✅ |
| 退出重进 | **10/15** ✅ |

## 四、绅士漫画：通过

- 胶囊「漫」→ 最新 20 卡（62P/18P/30P/13P/26P/118P/122P/112P…）✅
- 详情：`62P · 同人誌／漢化` + 开始阅读 ✅
- 阅读器：`1/62` → 点右缘 → `2/62` ✅

## 五、picacg 内测：通过（相关推荐已卡片化）

- 假数据列表 6 本（48P/54P/60P/66P/72P/78P）✅
- 详情：48 页 · 2 话、章節两话带各自进度（「读到 8 页 / 读到 4 页」）✅
- **相关推荐卡片**：「测试本·巨乳學姐 / 放課後の教室 / 巫女さん / 夏日海邊」四张卡（不再是 fake-recommend-N 文字链接）✅
- 点「放課後の教室」→ 进入它自己的详情「30 页 · 2 话」✅

## 六、WebDAV 设置页：到 CARE OF CLEARTEXT 已解

- 设置 → 高级 → 滚到底：**WebDAV 同步**区有「测试连接 / 立即同步 / 上次同步（还没同步过）」三项 ✅
- 服务器地址填 `http://10.0.2.2:18080` 后，logcat **没有 CLEARTEXT 报错**（上轮仓库在这条上被拒）。
- 直接验证 APK 打包内容：

```
aapt2 dump xmltree 很太之家.apk --file res/xml/network_security_config.xml
  domain-config cleartextTrafficPermitted=true
    domain 10.0.2.2
    domain 127.0.0.1
    domain localhost
```

debug 包放行明文，release 沿用 main 的空配置 ✅。

说明：本地没起 WebDAV 服务，所以「测试连接」没有成功结果可看；这轮只验「三项都在 + 不再报 CLEARTEXT」。

## 七、版本

`180284` / 1.15.220-SNAPSHOT（≥ 180273 ✅）。

## 证据

`qa-evidence/webdav-settings.png`（三项）、`webdav-test-result.png`（填 10.0.2.2 后的状态）、
`hp3.db` / `hp3.db-wal`（hitomi 进度未落库的库快照）。
