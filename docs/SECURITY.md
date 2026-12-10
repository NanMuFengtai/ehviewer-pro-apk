# HentaiWorld 安全现状与加固记录

> 用户 12-10 的要求：「软件安全这块你们也要重视起来」。这份文档记录**实际做了什么、验到什么、还剩什么**，
> 不写「已加强」这种没有证据的话。最后更新 2026-12-10 夜。

## 1. 一句话结论

安装包的身份已经干净（自家 release 签名、无高危权限、不可备份、禁明文流量），**账号凭据的落盘这一轮修掉了最脏的一处**
（禁漫 cookie 明文）；杀软的「高风险」判定**没法在本机验**，只能靠真机或哈勃/VT。

## 2. 这一轮改了什么

| 项 | 之前 | 现在 | 证据 |
|---|---|---|---|
| 签名 | debug 证书（`4ba6c010…`） | 自家 release：RSA 4096 / 30 年 / `CN=HentaiWorld, OU=NanMuFengtai`，SHA-256 `A3:50:77:AD:…:75:A7:DE` | `apksigner verify --print-certs` |
| 安装包权限 | 含 `REQUEST_INSTALL_PACKAGES` | **已删**；应用内更新改为把 APK 交给系统安装器 | `aapt2 dump badging` |
| 备份 | `allowBackup=true` | **`false`**（堵住 `adb backup` 把账号 cookie 拖走） | 同上 |
| 明文流量 | 未声明 | `network_security_config` 显式 `cleartextTrafficPermitted="false"` | 配置文件 |
| 可调试 | release `debuggable=false` | 保持 | `aapt2` |
| 禁漫 cookie | 明文写 `files/jm/auth.json`（含 `ipb_pass_hash`） | **AES-GCM + AndroidKeyStore 加密**，老文件读到自动迁移 | 设备实测，见 §4 |
| 日志 | — | 全仓 194 处 `AppLog` 里没有一处打印 cookie/token/密码 | 全量 grep |

## 3. 各站点凭据的存储现状

| 站点 | 存什么 | 加密 | 位置 |
|---|---|---|---|
| 哔咔 | 邮箱 + 密码（AES-GCM）；**token 只在内存** | ✅ | DataStore + AndroidKeyStore |
| 禁漫 | cookie 整串（含 `ipb_pass_hash`） | ✅ 本轮修好 | `files/jm/auth.json`（密文） |
| E 站 | cookie（`ipb_member_id` / `ipb_pass_hash` / `igneous`） | ⚠️ 明文，但在系统 `CookieManager`（`app_webview/Cookies`）里 | 应用沙箱 |
| nhentai | access/refresh token | ⚠️ 明文（同目录） | 应用沙箱 |
| WebDAV | 用户名 + 密码 | ✅ AES-GCM | `files` + AndroidKeyStore |

E 站与 nhentai 那两处明文在应用私有目录里，**未 root 的设备上取不到**；`allowBackup=false` 之后
也没法用 `adb backup` 拉走。要再稳妥就得统一走 SecretBox，列在下一轮。

## 4. 禁漫 cookie 加密的验证过程（可复跑）

```bash
# 1. 造一份明文 auth.json 塞进 debug 包的应用目录
adb shell "run-as com.nmft.hentaiworld.app.debug sh -c 'printf %s \"{\\\"cookie\\\":\\\"ipb_member_id=1; ipb_pass_hash=deadbeef\\\",\\\"user\\\":{\\\"uid\\\":\\\"6675925\\\",\\\"username\\\":\\\"plaintext-test\\\"}}\" > files/jm/auth.json'"

# 2. 进 设置 → 账号（页面会先 JmAuth.load()）
# 3. 读回文件
adb shell "run-as com.nmft.hentaiworld.app.debug cat files/jm/auth.json"
```

期望与实测一致：

```json
{"cookie":"","user":{"uid":"6675925","username":"plaintext-test", ...},
 "cookieCipher":"ESCqlUQnIqsLedigI+riRmcZK11V3wSvVtxriOxIMOa..."}
```

明文 cookie 字段已清空，密文进 AndroidKeyStore 保护的密钥；账号页同时显示 `plaintext-test`。

## 5. 还剩的风险（按优先级）

1. **E 站 / nhentai 的 token 仍是明文**：统一改用 `SecretBox` 即可，改动面小，排在下一轮第一件。
2. **杀软误判未验证**：模拟器里没有腾讯引擎，报毒等级只能靠真机安装或 [腾讯哈勃](https://habo.qq.com) / VirusTotal 上传。
   已经做的静态治理（正式签名、去安装包权限、`debuggable=false`、体积 140.6 MB→12.4 MiB）都是引擎打分的输入项，
   但**不保证清零**——渠道包 + 成人内容这两条底色改不掉。
3. **域名常量仍是明文**：包内直接写着 e-hentai / exhentai / hitomi / nhentai / 18comic，静态扫描一眼命中。
   变形处理（分片拼接、运行时还原）可以降低命中，但要先拿哈勃报告做对照，否则改了也不知道有没有用。
4. **WebDAV 上传的同步日志**是否带标题等敏感内容，还没逐字段核过。
5. 签名密钥只有两处备份（仓库外 `D:\dev\credentials\` 与 `.private-signing/`），**丢了就再也不能覆盖升级**。

## 6. 复跑清单

```bash
# 签名与权限
BT=$ANDROID_HOME/build-tools/37.0.0
$BT/apksigner.bat verify --print-certs out/HentaiWorld-*.apk
$BT/aapt2.exe dump badging out/HentaiWorld-*.apk | grep -E "^package|uses-permission|application-label"

# 组件导出面
grep -n 'android:exported="true"' app/src/main/AndroidManifest.xml

# 凭据泄漏面
grep -rn "AppLog\.[iwe](" --include=*.kt app/src/main | grep -iE "cookie|token|password|passwd"
```
