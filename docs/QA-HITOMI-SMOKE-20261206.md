# hitomi 冒烟回归结果（2026-12-06）

> 被测：`origin/main` @ `9c6a8c1`，干净 worktree `D:\dev\EhViewerPro-qa`（分支 `chore/hitomi-qa`）。
> 环境：全新 AVD `qa-20261206`（android-34 google_apis x86_64，冷启动、未复用任何旧 AVD），代理 `10.0.2.2:7890`。
> 构建：`.\tools\dev-build.ps1 -Abi universal` → `BUILD SUCCESSFUL in 12m 25s`，`out\很太之家.apk` 131.6 MB。

## 结论一句话

**六项冒烟全部通过；渔夫报的「阅读器不翻页」在干净 AVD 上不复现——不是死在翻页，是方向语义：阅读器默认 RTL（日漫），第 1 页上「左滑 / 点右缘」本来就是"上一页"，看起来像坏了。**

## 一、逐条结果

| # | 项 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 最新页 25 卡 + 封面出图 | ✅ | 滚动全程统计到 **25** 个 `nP · lang` 卡片元信息；封面首屏约 15s 出图（冷缓存+代理），`qa-evidence/06-hitomi-list-wait.png` |
| 2 | 热门/今日、热门/本周 | ✅ | 时段 chips 今日/本周/本月/全年 齐全，两个时段都有数据；`09-hitomi-popular-today.png`、`10-hitomi-popular-week.png` |
| 3 | 详情 4380650 | ✅ | **18 頁**、作者 **fei**、english / doujinshi、`#4380650`；标签 2 组（female/big breasts/collar/mouth mask/stockings + full censorship/rough translation）；相关推荐 5 张；底部按钮顺序 下載 / 收藏 / 閱讀（阅读最右）；`11-detail-4380650.png` |
| 4 | 阅读器第 1 页 → 第 2 页 | ✅（方向为 RTL，见第二节） | 第 1 页原图；右滑 → 2/18 → 3/18；左滑 → 回 2/18；`12-reader-p1.png`、`14-reader-p2.png` |
| 5 | 搜索 / 标签 | ✅（有一处语法差异，见第四节） | 搜索 `big breasts` 出结果；点详情里 `big breasts` 标签进标签浏览出结果；`16-search-bigbreasts.png`、`18-tag-browse.png` |
| 6 | 断网错误页 + 恢复 | ✅ | 断网进列表出「网络连接失败，hitomi 需要代理或 VPN」+「重试」；恢复网络点重试，列表正常回来；`23-offline-error.png`、`24-recovered.png` |

## 二、翻页问题定位（结论：不是 bug）

阅读器实际行为矩阵（每次操作都回读页码，18 页基准）：

| 操作 | 结果 |
| --- | --- |
| 左滑（屏幕 900→200） | 第 2 页 → **第 3 页不变**（= 上一页，第 1 页时无动作） |
| 右滑（屏幕 200→900） | **1 → 2 → 3**（= 下一页） |
| 点左区（x≈250） | **2 → 3 → 4**（= 下一页） |
| 点右区（x≈850） | **4 → 3**（= 上一页） |

根因在 `app/src/main/kotlin/com/hippo/ehviewer/ui/reader/ReaderScreen.kt:252-254`：

```kotlin
val readingMode by Settings.readingMode.collectAsState {
    when (it) {
        ReadingModeType.DEFAULT -> if (webtoon) ReadingModeType.WEBTOON else ReadingModeType.RIGHT_TO_LEFT
        ...
```

`ReaderScreenArgs.Hitomi(id, page)` 不带方向字段（`ReaderScreen.kt:155`），所以沿用全局默认：非条漫 → `RIGHT_TO_LEFT`。
RTL 下「下一页」在左边，于是**手指要往右划（内容往左走）才是下一页**；渔夫在第 1 页按 LTR 习惯左滑、点右缘，正好都是"上一页"，所以看起来完全不动。

不是回归，也不需要改翻页代码。要改的话只有两个选项，交码匠定：
1. 阅读器里显示一次「本作按从右往左阅读」的轻提示（ hunters 成本最低）；
2. 给 `ReaderScreenArgs` 加 `direction`，hitomi 一律按 LTR（与 PicaComic 的 hitomi 观感一致，但和 E 站设置分裂）。

## 三、CI 结论：红在签名 secrets，不是代码

run `47552019343`（main @ 9c6a8c1）在 **Restore original signing for trusted builds** 失败：

```
##[error]Trusted builds require the original signing credentials.
```

该步骤的条件是 `github.event_name == 'push'`，也就是**每次推 main 都要求**四个 secrets：
`ANDROID_KEYSTORE_BASE64` / `ANDROID_STORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`。
仓库里这四个都是空的（日志里打印为空值），所以失败；后面的 `Check, test, lint and build` 全被跳过（日志里是 `-`），CI 其实**一次都没跑到构建**。

跑到这一步之前这些是绿的：Rust format/Core+JNI 测试/Android Clippy、verification 工具、**Verify Kotlin boundaries and language policy**（架构检查已经过了）。

要二选一：
1. 把原版签名的 keystore 配成 secrets（发布才真需要）；
2. 把这个步骤收窄为只在 `workflow_dispatch`/release 时要求签名，平时 push 用 debug 签名。

## 四、发现的问题清单（按优先级）

1. **搜索框不支持标签命名空间语法**：输入 `female:sole female` → 「没有结果」；但从详情点同名标签能出结果。搜索框把整串当关键字了。属体验问题，不影响验收路径。
2. **首次进 hitomi 列表封面约 15s 才出**（冷缓存 + 模拟器走代理）。真机上会快，但如果长期这样就该查封面是否走了磁盘缓存。
3. 阅读器点按区域的提示文案是英文 `Left`/`Right`，中文包里没本地化。
4. （已确认非问题）翻页方向 RTL，见第二节。

## 五、版本号核对（码匠要求）

| 项 | 值 | 核对 |
| --- | --- | --- |
| 包名 | `moe.tarsin.ehviewer.pro.debug` | ✅ 与 Pro 一致（不是 `moe.tarsin.ehviewer.debug`） |
| versionCode | `180127` | ✅ `180077 + commitsSinceBase`，`versionBaseCommit=e32f0d6`，`git rev-list --count e32f0d6..HEAD` = **50** |
| versionName | `1.15.63-SNAPSHOT` | ✅ `1.15.(13 + 50)`（`versionBasePatch=13`） |

即版本号按提交数自动递增，口径正确。

## 六、复现命令

```powershell
git worktree add ..\EhViewerPro-qa -b chore/hitomi-qa origin/main
copy local.properties ..\EhViewerPro-qa\      # sdk.dir=D:/dev/android-toolchain/sdk
cd ..\EhViewerPro-qa
.\tools\dev-build.ps1 -Abi universal

# 全新 AVD（avdmanager 因缺 emulator/package.xml 不可用，手工建）
#   ~/.android/avd/qa-20261206.ini + qa-20261206.avd/config.ini
emulator -avd qa-20261206 -no-window -no-snapshot -no-boot-anim `
  -http-proxy http://127.0.0.1:7890 -gpu swiftshader_indirect
adb -s emulator-5554 shell settings put global http_proxy 10.0.2.2:7890
adb -s emulator-5554 install -r out\很太之家.apk
adb -s emulator-5554 shell am start -n moe.tarsin.ehviewer.pro.debug/com.hippo.ehviewer.ui.MainActivity
```

截图与 UI dump 在 `D:\dev\EhViewerPro-qa\qa-evidence\`（26 MB，未入库）。
