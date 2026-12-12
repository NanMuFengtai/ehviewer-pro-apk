# 数据层四条链路回归（1.0.108 · 2026-12-12 夜）

按码匠的派活，在正式版 `1.0.108` 上把已经做完的四条链路重走一遍，**不新加功能**。
结论先说：**三条能走、一条被安全策略挡住（有可改的文案问题），另有一个功能其实不存在**。

> 设备说明：`5554` 是质检的机位、他今晚也在跑 14 步脚本，所以我把正式包 `1.0.108`
> 装在自己的 `5558` 上跑（同一个包、同一份代码），`5554` 一个字节没写。
> 需要放宽明文策略的那一段用我在 `feat/data-regression` 上编的 debug 包，
> 它的 `network_security_config` 本来就只给 `10.0.2.2/127.0.0.1/localhost` 开口子。

## 一、下载导出 / 导入

**做了什么**：在 hitomi 下了一本 16 页（`#4399121`），检查下载页状态；重启后再看一遍。

**实际**：

| 时点 | 下载页显示 |
|---|---|
| 刚下完 | `已下载 16/16 · 2.4 MB · 刚刚` |
| 杀进程重启后 | `已下载 16/16 · 2.4 MB · 刚刚`（没退化） |

**顺带验掉两个已知坑，都没复现**：

- 「`finished` 不落库、重启后显示 0/N」——没复现。启动时对账会把盘上页数写回，卡片直接对。
- 「第一次进下载页显示 Idle」——没复现，第一次进来就是 `已下载 16/16`。

**没做成的两件，如实说**：

1. **导出没跑起来**：导出要进多选态（长按条目）。用 `adb input swipe x y x y 900` 和
   `input motionevent DOWN/UP` 两种方式长按，都被当成点击、直接进了详情页，进不去多选。
   这是 adb 手势在 Compose 上的老问题，不是功能坏了——但**我没验到，就不算绿**。
   同机位手点一次只要十秒，谁方便时补一下。
2. **「从归档导入回来」这条路不存在**：全仓搜过，`CbzArchive` 只用于导出时的暂存
   （`spider/CbzArchive.kt`、`picacg/PicacgDownloader.kt`），没有任何「选一个 cbz 导回下载库」
   的入口。所以这一步不是回归失败，是**功能没做**。要做的话是新需求（读 cbz → 写回
   `DOWNLOAD_DIRNAME` + 页图 + `pages.json`），不属于今晚的回归范围。

## 二、WebDAV 同步

**做了什么**：起 `tools/webdav-test-server/server.py --port 18080`，在 1.0.108 上走三步向导
（填地址 → 测试连接 → 首次同步），地址 `http://10.0.2.2:18080/ehviewer-pro`。

**卡在第 2 步（测试连接）**，原文：

```
网络不通：网络请求失败（PROPFIND）：CLEARTEXT communication to 10.0.2.2
not permitted by network security policy（1483 ms）
```

**根因是安全策略生效，不是网络问题**：`app/src/main/res/xml/network_security_config.xml`
里 `base-config cleartextTrafficPermitted="false"`，正式包对**所有域名**禁明文。
而向导自己的示例里写着「本地 / 其他 WebDAV · `http://192.168.1.10:8080/dav`」——
**示例和策略互相打架**：用户照着填，永远连不上，看到的仍是一段平台原文。

同类影响面：群晖 WebDAV 默认 http:5005、自建 http、局域网 NAS，在正式版上都连不了。

**引擎本身是好的**（同一台测试服务，hostTest 真跑）：

```
:core:data:testAndroidHostTest --tests '*WebDavEndToEnd*'
TEST-com.ehviewer.core.sync.WebDavEndToEndTest.xml  tests=8 skipped=0 failures=0
```

所以「同步逻辑」没坏，坏的是**正式包只允许 https，而没把这件事告诉用户**。

**这轮改了什么**（`feat/data-regression`）：把这段平台原文翻成人话，并给下一步。

```kotlin
// SyncTestConnection.networkFailureText()
"这个地址是 http，正式版只允许 https（安全策略禁止明文流量）。请在服务端启用 https，或把地址换成 https://…"
```

新增两条单测：明文报错必须被翻译（且不得再出现 `CLEARTEXT`、不得说成「网络不通」）；
普通网络失败保留原始原因。

**需要拍的板**（属于安全策略，不归我单方面改）：

- 方案 A（保守）：保持全站禁明文，向导里把 http 示例换成 `https://`，并在输入框下方写一句
  「只接受 https；局域网 http 请先给服务端配证书」。
- 方案 B（放开局域网）：`base-config` 放成 `true`，再给各内容源域名写
  `domain-config cleartextTrafficPermitted="false"`——内容源全部 https，不受影响；
  用户自填的 http WebDAV 能用。代价是「禁明文」不再是全局铁律。
- 我推荐 A + 在同步失败时给一句「你的地址是 http」的定向提示（本轮已做提示部分）。

**根目录不存在那两个提示语**：`SyncTestConnection.messageFor` 的四种组合都在，
`SyncTestConnectionMessageTest` 里已有 5 条用例（含「根目录不在但能建」必须说『首次同步会自动创建』、
「不在也建不出来」必须说『同步会失败』且不许指向权限）。设备上没走到——被上面那条策略挡在
第 2 步，没法在真机上看四态文案。

## 三、收藏互转（本地 ↔ 站内）

**未验**。本地 → 站内、站内 → 本地的双向都要**站内有账号**：

- E 站：`127.0.0.1:7890` 这条出口被 E-Hentai 判自动抓取、封了 23 小时，列表都进不去；
- 哔咔：需要登录，我这边没有账号；
- 禁漫：需要登录。

代码侧的入口还在（`CommonOperations` 的 `FavoriteTransfer`，单源失败只跳过该源：
`NOT_SIGNED_IN` / 失败文案都分开），但**没有真机证据，标未验**。

## 四、配置导出 / 导入

**做了什么**：导出 → 改 JSON 里的值（bool/int/string 各改一个）→ 导入 → 杀进程重启 → 再导出比对。

**结果：键名与类型原样往返，用户可配置项全部生效。**

| 键 | 导入文件 | 重启后导出 | |
|---|---|---|---|
| `recent_download_label` | `string "RT-123"` | `string "RT-123"` | ✅ |
| `gallery_site_2` | `int 3` | `int 3` | ✅ |
| `need_sign_in` | `bool false` | `bool false` | ✅ |
| `clipboard_text_hash_code` | `int 424242` | `int 3392903` | ⚠️ 被运行期重写 |
| `app_link_verify_tip` | `bool false` | `bool true` | ⚠️ 被运行期重写 |

两个 ⚠️ 不是导入丢了类型，是 **App 启动时自己会写**：

- `MainActivity.kt:904`：启动时若 `appLinkVerifyTip == false`，弹「App links not verified」，
  用户点一下就把 `true` 写回去；
- `MainActivity.kt:587`：启动时剪贴板内容和上次不同就重算 `clipboardTextHashCode`。

直接读设备上的 DataStore（`files/datastore/*.preferences_pb`，用 `adb pull` 取原始二进制、
按 protobuf 解）确认过：导入后三个键就是上表的值，另两个是启动时被覆盖的。

**一个环境坑**：`adb shell cat` 读二进制会做 LF→CRLF 转换，`.preferences_pb` 会被读坏；
必须先 `cp` 到 `/sdcard` 再 `adb pull`（和 `eh.db` 那条老坑是同一个）。

## 五、这轮改了哪些文件

| 文件 | 改动 |
|---|---|
| `app/src/main/kotlin/com/hippo/ehviewer/sync/SyncTestConnection.kt` | 明文策略报错 → 人话 + 下一步 |
| `app/src/test/kotlin/com/hippo/ehviewer/sync/SyncTestConnectionMessageTest.kt` | +2 条用例 |

没碰表结构、没碰迁移、没碰下载器。
