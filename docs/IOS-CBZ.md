# iOS 的 CBZ 导出（M4）

状态：**已实现**（2026-12-07，分支 `feat/ios-cbz`，基于 main `4a88421`）。
对齐 Android 的 `CbzArchive` + `SpiderDen.archive()`（`docs/MULTI-SOURCE-DOWNLOAD.md` §4）。

---

## 1. 为什么自己写 zip

iOS 没有 `java.util.zip`。图片本来就压不动，所以只需要 **STORED（不压缩）** 的 zip：
local header + data，末尾中央目录 + EOCD。CRC32 自己算（表驱动，和 zlib/`java.util.zip.CRC32` 结果一致）。

`shared/.../download/StoredZip.kt`：

- `writeTo(path, entries)`：先写 `.part` 再 `atomicMove`；返回文件字节数
- `readEntries(path)`：只读中央目录，返回 `name/method/crc/size`，用于**写完读回校验**
- UTF-8 名字（flags `0x0800`）、DOS 时间戳

## 2. 打包规则（照 Android，不自创）

| 项 | 规则 |
|---|---|
| 条目顺序 | 页在前（`%08d.<ext>`，0-based 入参），`ComicInfo.xml` **最后一条** |
| 压缩 | 全部 STORED（`method == 0`），每条 `size > 0` |
| 文件名 | `<gid>.cbz`（gid 取清单里的 `galleryId`） |
| 位置 | **落在各自的下载目录里**：单话在书名目录，多话每话一个包在该话子目录（`01-…/`） |
| 原子性 | 先写 `.part` 再改名；写完读回校验，失败即报错（不会留半个包冒充成品） |

`ComicInfo.xml` 字段对着 Android `ComicInfo.kt` 取：`Series`（书名/章节名）、`Penciller`（作者）、
`Genre`（标签）、`LanguageISO`、`Web`（站点链接）、`PageCount`（**实际打包页数**，Android 也这么覆盖）。
iOS 没有 Android 的 Room 元数据，导出时尽力从 core 拉一次详情补作者/标签；**拉不到就只写书名、页数、链接**
（离线导出不能因为补元数据失败就失败）。

## 3. 导出交互

下载页每本下载完成后多一个「导出 CBZ」：

1. 点它 → 后台打包 → 读完回校验（条目数 = 页数 + 1、末条是 `ComicInfo.xml`、全 STORED）
2. 成功后行内显示「已导出 N 页 / X MB」，并**直接弹系统分享面板**（`UIActivityViewController`）
   ——「存储到文件」或发到别的 App；文件留在下载目录里，**没有塞 Caches**
3. 失败显示具体原因（缺页、清单坏了、写盘失败）

## 4. 冒烟

| 路由 | 做什么 | 看什么 |
|---|---|---|
| `downloads-cbz` | 确保 4383139 已下载 → 导出 → 弹分享面板 | 分享面板截图；诊断日志 `[cbz] wrote …` / `[cbz] file … entries=7` |

workflow 会把 `Application Support/downloads` 整份拷进产物，并单列 **`*.cbz` 的文件名 + 字节数**，
所以「生成 / 条目数 / 能打开」三条都能在产物里复核：

- 生成：`4383139.cbz` 出现在 `downloads/hitomi/4383139-ISH BARBARIA/`
- 条目数：日志里 `entries=7`（6 页 + `ComicInfo.xml`），和页数对得上
- 能打开：`StoredZip.readEntries` 读回中央目录成功（CRC/大小逐条校验通过才算导出成功）；
  另外 CBZ 结构与 Android 一致，可以把产物拖到任何漫画阅读器里打开

## 5. 已知限制

1. **多话本每话一个包**（Android 的定法），没有"整本一个包"的选项。
2. **没有「保存到哪个目录」的选择**：走系统分享面板，由用户决定存哪。
3. **导出不删源文件**：Android 有 `postArchive` 在读完之后清理，iOS 这版不删（删了会影响离线阅读）。
4. **picacg 还用不上**：iOS 没有 picacg 源，多话打包路径要等源接上。
5. **E 站不支持**（iOS 不提供 E 站下载）。
6. 导出是**前台任务**：包很大时不要切走（切走进程被挂起，回来继续，但会慢）。
