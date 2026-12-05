# P0 复验 + 293f946 抽查（2026-12-06）

被测：`origin/main` @ `293f946`，本机增量构建 `out/很太之家.apk`
版本：`moe.tarsin.ehviewer.pro.debug` / `180181` / `1.15.117-SNAPSHOT`，native-code 三 ABI 齐全。
设备：AVD `qa-20261206`（emulator-5554）。

## 一、P0（空下载表启动崩溃）——已修复，三段全过

`DownloadManager` 的 `EmptyList as MutableList` 已改 `toMutableList()`（`DownloadManager.kt:79`、`EhFilter` 一并改）。复验路径：

| 场景 | 操作 | 结果 |
| --- | --- | --- |
| 全新安装 + 下载表为空 | `adb uninstall` → `adb install` → 冷启动 | **0 崩溃**，进主界面 |
| 有下载记录 | 种一条 DOWNLOADS/DOWNLOAD_DIRNAME 行 → 启动 | **0 崩溃** |
| 删空下载记录 | 清空 DOWNLOADS/ARTISTS/DIRNAME → 重启 | **0 崩溃**，无 `ExceptionInInitializerError` |

日志里全程 `grep -c "FATAL EXCEPTION" = 0`，也没有 `ClassCastException|DownloadManager` 相关异常。

## 二、v24 → v25 迁移抽检

把上一轮导出的 v24 库（3 画廊 / 2 历史 / 1 本地收藏 / 1 下载 / 1 进度）推进 `databases/eh.db`，启动 180181：

| 项 | 结果 |
| --- | --- |
| 崩溃 | 0 |
| `pragma user_version` | **25** |
| 行数 | GALLERIES 3 / HISTORY 2 / LOCAL_FAVORITES 1 / DOWNLOADS 1 / PROGRESS 1 / FTS 3，全部一致 |
| SITE | 全 `eh` |
| 新列 | `GALLERIES.LOCAL_FAVORITED` 存在；gid 203 为 `1`，与 LOCAL_FAVORITES 里那一行对得上（M2 拆义迁移正确） |
| FTS | `MATCH '中文*'` → 1,2 命中 |

## 三、干净复验三项

| 项 | 结果 |
| --- | --- |
| `language:chinese` | ✅ 出结果（首条 313P 中文画廊，ZH 角标） |
| `female:sole female` | ⚠️ 查询确实提交了（标题显示该串），但结果 **Timeout**，不是「没有结果」 |
| 阅读器中文点按提示 | ❌ 未验到：全新安装后 App 语言回到英文，切中文要重装/重启，本轮时间不够 |
| 封面二次启动读盘 | ❌ 未验成：这台模拟器跑了一整天，冷启动首帧约 40s，4s/12s 截图都还在启动图 |

`female:sole female` 的 Timeout 要渔夫看一下：JVM 探针是 5 条 hasMore=true，设备上是超时。两个可能——URL 里的空格没编码（`female:sole female` 直接拼进 `/n/tag/...`），或者代理链路慢超了 8s/15s 超时。

## 四、CI（run 47575643951，293f946）

红在 **Build and test Kotlin verification tools**：

```
SnapshotPackagingTest > stagesExactlyFourConventionallyNamedSnapshotApks FAILED
  java.lang.IllegalArgumentException at SnapshotPackagingTest.kt:17
102 tests completed, 1 failed
```

原因是我上一版 `APP_ID` 修复漏了三处：`Snapshots.kt:13`、`Release.kt:168`、`Release.kt:209` 仍在用旧包名 `moe.tarsin.ehviewer`。
已在 `chore/hitomi-qa` 的 `c9b037e` 补齐，本地 `SnapshotPackagingTest` 通过；`VerificationTest` 剩 4 条失败是 POSIX 权限类用例（Windows 环境限制，Linux CI 上通过）。
**需要重跑一次 CI** 才能确认这个 run 会绿。
