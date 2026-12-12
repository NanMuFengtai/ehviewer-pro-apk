# HentaiWorld 任务总表（2026-12-10 立）

> 这份是唯一的总表。每晚开工先看这里，做完一项勾一项；数字与结论以本表 + `docs/ACCEPTANCE.md` 为准。

## 0. 现状基线（12-11 21:10 夜间收口）

| 项 | 值 |
|---|---|
| 代码 | `main` 本地到 `8d72588`（待推 2 个提交：i18n 标题、配置 exportedAt） |
| 发布 | GitHub 正式版 **`v1.0.74`**（universal，自家签名，Latest）；`v1.0.70` 是上一版 |
| 测试 | app / core:common / core:data 全绿，`lintRelease` + `spotlessCheck` 通过；仪器测 `LocalFavoriteMirrorTest` 3 条在 shubook 上过 |
| 冒烟 | `tools/qa-smoke.sh` 10 步在 5560 全绿（步 10 带 `--apk` 才跑覆盖安装） |
| 磁盘 | 删了 17 个已合并 worktree，`D:` 47G 余量 |

### 12-11 夜完成（第三段）

- **全部收藏页**：长按一行 → 确认 → 先删站内（`SourceFavorites.remove`）、成功后清本地镜像；站内失败保持原样并说明原因。
- **从各站同步收藏**：`FavoriteSync` —— E 站走网络收藏夹分页（最多 10 页），另外三源走 `SourceFavorites.list`（各 3 页），单源失败只跳过该源。
- **合并下载页**：行内细进度条（只有未完成且有总页数时显示）、回到前台自动重读、右上角跳「下载管理」（按当前筛选的源决定进哪一页）。
- **i18n**：合并历史/下载页标题走资源；base 的「The World is Big and the panda sit alone」换成 `Nothing here yet`。
- **冒烟判据去语言依赖**：`drawer_is_open` 之前只认中文「关闭导航菜单」，英文机上假红；步 9 的入口正则也改成「全部收藏|All favourites」（原来会匹配到各源自己的收藏页，假绿）。
- **配置导出**：真机上导出成 `hentaiworld-config-<时间戳>.json`，键名 + type 标签往返；`exportedAt` 修正为真实时间戳。

## 0b. 原基线（12-11 19:45）

| 项 | 值 |
|---|---|
| 代码 | `main` = `fbb19db`（已推），合入 `feat/unified-data-read`、`feat/source-favorites`、`chore/qa-smoke`、`chore/hitomi-qa` |
| 测试 | app / core:common / core:data 全绿；`spotlessCheck` + `lintRelease` 通过（含合并进来的 15+17 条新单测） |
| 新 IA | 抽屉＝源胶囊（折叠）+ 收藏/历史/下载三条全局合并入口 + 左下角齿轮设置；各源列表不再有下载/历史行 |
| 数据合并 | `UnifiedHistory` / `UnifiedDownloads` / `localFavoritesAll` 三套只读聚合；收藏双写已在四个详情页接线 |
| 配置导出 | 高级设置 → 导出配置到下载目录 / 导入配置（JSON，键名+类型原样往返） |
| 磁盘 | 清掉 17 个已合并的旧 worktree，`D:` 从 606M 回到 47G；**还挂着 8 个正在用的，别删** |

### 12-11 夜完成（第二段）

- **抽屉统一（规范 IA-UNIFIED）**：源胶囊折叠式、宽度 min(84%, 320dp)、顶部渐变收到 8%/30%、三条全局入口、左下角齿轮（content-desc=设置）。
- **合并历史 / 合并下载 / 合并收藏**三页：chip 按源筛，行内源标记（E/N/H/漫/禁/哔 + 色），点条目按站点回原源详情。
- **收藏双写**：E 站设网络槽位时补写本地、禁漫/哔咔/nhentai 收档成功后镜像本地；本地失败只记日志。
- **配置导出/导入**：`core` 加 Preferences 原样导出，app 层 JSON（Set/ByteArray 带 type 标签，避免 Int/Long/Float/Double 混淆）。
- **测试设施**：`docs/QA-SMOKE.md` + `tools/qa-smoke.sh`（9 步，失败留证 + 真实退出码），基线 948 条全绿。

## 0b. 原基线（12-11 10:10 热修）


| 项 | 值 |
|---|---|
| 代码 | `main` = `a8362a5`，unit 全过（app / core:common / core:data），`spotlessCheck` 绿 |
| 安装包 | `out/HentaiWorld-1.0.47-10047.apk`（12 MB universal，自家 release 签名）；GitHub 正式版最新 `v1.0.47`（`--latest`） |
| 仪器测 | `NavigationBackTest` 2 条在 shubook(AVD) 跑通：设置页 / 检查更新页按返回必须还在应用里 |

### 12-11 上午热修（用户真机报的三个致命问题）

1. **设置页返回键失效、检查更新页返回直接退应用**——根因是点抽屉「设置」时把设置也写进 `lastNavIndex`，而它参与 NavHost 的 `start` 计算，整张图以「设置」为起点重建，返回栈只剩一层。改为只记内容页（`isContentNav` / `rememberedNavIndex`），设置不进记忆。
2. **抽屉顶格、顶部按钮按不到**——`ModalDrawerSheet` 的 `windowInsets` 只给了 `Start`，没给 `Top`，站点胶囊压在状态栏下面，那一段点击被状态栏吃掉。补 `Top`。
3. **关于页元素清理**——删除 作者 / 声明 / 许可证 / 源码 / 最新版本链接；登录页那段「内容来自互联网…」声明一并删除。
4. 顺带：应用链接校验弹窗弹一次就记下（原来取消会重复弹、且取消也跳系统设置）；日志与导出包品牌改 HentaiWorld；硬编码繁体统一简体。
6. **应用内更新报「没有权限安装」且不跳转**——根因是 12-10 为压报毒删了 `REQUEST_INSTALL_PACKAGES`：没声明它，系统连「安装未知应用」的开关都不给这个应用建出来，设置里找不到、点安装只弹一句拒绝。已补回权限并接上授权跳转（`Updater.canInstallPackages` / `openInstallPermission`），下载前先查、装前再查一次。代价：权限面多一条，报毒分可能回升，取舍是「自更新必须能用」。真机验证整条链路：跳授权页 → 打勾 → 下载 → 系统安装器 → App installed。
5. **「检查更新」永远显示已是最新**——`Updater.checkLatest` 走 GitHub 的 `/releases/latest`，该接口排除所有 pre-release，而 CI 每晚发的就是 `-preview`，于是永远看不见新包。改为拉 `/releases?per_page=30`，跳过草稿与无 APK 的条目，按构建时间取最新，APK 优先 universal；补 `UpdaterPickTest` 5 条。发版侧同时补了一个**正式版** `v1.0.45`（`gh release create --latest`），旧版 App 也能看见。

回归网：`NavStartIndexTest`（5 条，钉 `lastNavIndex` 准入规则）+ `NavigationBackTest`（2 条，仪器测真按返回）。两条都必须进每日 08:00 收工的必跑项。

## 0b. 原基线（12-11 08:00 收工）

| 项 | 值 |
|---|---|
| 代码 | `main` = `857fbaf`，测试全过（app / core:common / core:data），`spotlessCheck` + `lintRelease` 绿 |
| 安装包 | `out/HentaiWorld-1.0.41-10041.apk`（12 MB universal，自家 release 签名） |
| 品牌 | HentaiWorld / `com.nmft.hentaiworld.app`，图标按 logo 重做（自适应 + 单色） |
| 作息 | 09:00–18:00 静默；18:00 详细规划；07:00 收尾；08:00 出包 + 300 字日报 |

### 12-11 夜完成（按线）

**内容源**
- 哔咔「内测假数据」整体下线：账号页三个假数据开关、标题/站点标签/列表/详情里的「内测」「(beta)」全清；`Settings.picacgFake`、`PicacgRepository.fakeMode()`、`PicacgDownloadGlue.kt`、`PicacgFakeImages.kt` 一起删。判据是**解 dex 后 grep**：`内测`=0、`(beta)`=0，阳性对照「去登录」=1。
- `PicacgFake` 保留为测试夹具（iOS 冒烟路由还引用），生产零引用。

**界面 / UX（按皮匠 UX-AUDIT 17 条，落地前三条）**
1. 设置首页删掉旧「EH」入口（10→9）；「浏览站点」从登录态里放出来；E 站站内设置改从「账号 → E-Hentai → 站内设置与标签」进。
2. 切站点保留位置：每源记 `lastNavIndex`。**坑**：换源会让 NavHost 带新 `start` 重建，只在 onSwitch 里 navigate 会被重建冲掉，记忆值必须参与 `start` 计算。
3. 抽屉顶部原版熊猫大图删除，不滚动即可看全导航项。

**数据层**
- 新包名整库导入真机验通（旧包名导出 → HentaiWorld 导入，四表条数一致、schema v27、`foreign_key_check=0`），补 `foreignCheck` 入口。

### 没验成 / 待补

- **报毒等级**：模拟器没有腾讯引擎，只能真机或 VirusTotal（需要 API key）。已做静态治理，不保证清零。
- **账号页重做（UX #4-6）**：账号页 4 行无分组无直达按钮、E 站「想导 Cookie 得先点退出登录」、哔咔退出无确认——排下一轮。
- **PicacgFake 彻底挪进 commonTest**：等 iOS 冒烟代码处理（果匠停工中）。

### 真账号状态（12-10 白天实测，`tools/source-login-check.py` 可复跑）

| 站 | 结果 |
|---|---|
| 哔咔 picacg | ✅ 登录 OK（token 491），资料 OK 等级 3，列表 20 本/共 145904 本 |
| 禁漫 jm | ✅ 登录 OK，`nanmufengtai`，等级「蘊含的太陽」，收藏 32/4000，AVS 有 |
| E 站 | ✅ Cookie 有效，exhentai 里站可进，收藏 50 条/页、10 个分类 |
| 哔咔收藏 | ❌ `users/favorites` 五个写法全部 404（网关无此路由），待查真实路径 |

---

## 1. 12-10 夜的计划（已执行完，结果见 §0）

按顺序做，前一项不绿不做下一项。

1. **合分支压基线**：`dce78ba`（果匠，文档）、`ebb9f57`（书虫，存储占用）；跑全量测试对齐 919。
2. **换品牌**：applicationId / namespace → `com.nmft.hentaiworld.app`；显示名 HentaiWorld；图标切两版（猫头前景 + 粉底背景做自适应图标，带字那版留关于页）。
3. **出正式签名**：生成 release keystore，密码与文件备份两处（仓库外 + 交接文档写位置不写密码）。
4. **出第一个 HentaiWorld 正式包**：release 签名、可安装、版本号重置为 1.0.0 / 10000。
5. **三站真链路**：哔咔（登录→列表→详情→按话下载）、禁漫（登录→列表→详情→去乱序阅读→收藏 32 本）、E 站（网络收藏 → 收藏互转）。
6. **哔咔收藏 404**：换路径/换分流/查 PicaComic 最新实现，找出真实接口。
7. **皮匠 UI 方案**：下发原话与边界，收《设计规范》+《界面重构方案》，开始落账号页拆分。

## 2. 短线（本周 12-11 ~ 12-17）

| # | 事 | 判据 |
|---|---|---|
| S1 | 账号体系拆分：设置里「账号」独立一页，一行一个站（状态/切换/退出/失效重登）；换源、站点筛选、默认站点回页面 | 真机上能一处管全部账号，设置页不再混入页面功能 |
| S2 | 按皮匠稿子落地 UI 重构（分批：导航 → 设置 → 列表/详情 → 阅读器 → 下载） | 每批一个包，动效无白闪/波及残留 |
| S3 | 数据迁移：旧库导出 → HentaiWorld 整库导入 | 换包名后能搬收藏/历史/下载记录 |
| S4 | 计数口径设备验（全部 / 默认 / 各标签三桶之和 = 全部） | 上百本 + 多标签下三数一致 |
| S5 | 收藏互转设备实录（E 站 ↔ 本地，含 10 个夹） | 双设备各录一次 |
| S6 | 日志压实数据量复检 + 双机并发 S03/S04/S05/S09 | CI 上从 SKIP 转 PASS 或本地双机跑通 |
| S7 | 存储占用页验收（书虫 `ebb9f57`） | 真机总占用与 `du` 差 < 1% |
| S8 | 自动同步周期任务查询入口（质检缺 instrument 读取） | 能读到 periodic RUNNING/CANCELLED |
| S9 | WebDAV 真实服务端兼容（Nextcloud / 群晖 / 坚果云） | 三家里至少一家完整跑通 |
| S10 | CI 守住：lintRelease 常绿、e2e job 级连续 success 累计到 8~10 次后再改成阻断 | 连续 8 次 job success |
| S11 | 本地 `:app:assembleDebugAndroidTest` corrosion 失败修复 | 本地能编出 test APK |
| S12 | 旧品牌残留清扫：字符串、图标、about、仓库名、CI 产物名 | 全局搜不到旧包名/旧名 |
| S13 | 安装报毒治理：正式签名、权限收敛（去 `REQUEST_INSTALL_PACKAGES` / `WRITE_EXTERNAL_STORAGE`）、`allowBackup=false`、域名变形 | 用小米/腾讯引擎复测，从「高风险」降到「未知/低风险」 |
| S14 | 安全加固清单逐条落地（见 3.1） | 每项都有验证结论，写进 `docs/SECURITY.md` |

## 3. 长线（本月及以后）

1. ~~**iOS 全量对齐**~~：**12-10 起停工**，用户决定先只把安卓做好，iOS 以后再说。代码留在分支上，不动、不占机位、不出包。

### 3.1 安装报毒与安全加固（12-10 新增，用户点名）

现象：升级安装被拦，提示「【高风险】包含病毒：a.gray.BulimiaTGen.h」（腾讯引擎的「灰色软件」家族，主要打未上架渠道包 + 成人内容/规避审查类应用）。

**降低误判（按收益排序）**
1. ✅ 换正式 release 签名（debug 证书权重极高）。
2. ✅ 去掉 `REQUEST_INSTALL_PACKAGES`（应用内更新改成把 APK 交给系统安装器）。
3. ⏸ 保留 `WRITE_EXTERNAL_STORAGE`：它带 `maxSdkVersion="28"`，只在 Android 9 及以下用于存图，不属于杀软关注点；去掉会让老机型保存图片失败。**结论：不改**。
4. ✅ `allowBackup` 改 `false`（顺带防 adb backup 把账号 cookie 拉走）。
5. ⏳ 域名常量拆分/变形，减少静态字符串命中成人内容特征。
6. ✅ release `debuggable=false`，不打包测试代码。
7. ⏳ 提交腾讯哈勃自查拿具体行为标签；误报走官方申诉（成人内容大概率驳回）。
8. 预期：能压到「未知/低风险」，**不可能保证清零**——渠道包 + 内容底色改不掉。

**正式签名（12-10 落地）**
- keystore：`D:\dev\credentials\hentaiworld-release.jks`（RSA 4096 / 30 年 / PKCS12，alias `hentaiworld`）
- 密码：`D:\dev\credentials\hentaiworld-keystore.txt` 与仓库内 `.private-signing/signing.properties`（已 gitignore），两处分开备
- 指纹：`SHA256 A3:50:77:AD:51:BF:DE:91:84:DC:E2:A3:AF:57:22:F3:D2:54:D3:13:CF:CA:51:5A:9E:E7:A9:CF:96:75:A7:DE`
- 丢失即意味着以后所有版本都不能覆盖升级，备份必须长期保管

**安全加固清单**
- 签名：keystore 与密码分两处备份，不进 Git；构建从环境变量读。
- 依赖：定期跑依赖漏洞检查（OkHttp / Coil / Room / 序列化）。
- 网络：`network_security_config` 显式禁明文；确认没有 `usesCleartextTraffic=true`。
- 组件：现有 1 个 `exported=true`，核对是否必须，其余一律关。
- WebView：已开 JS 但没加 `addJavascriptInterface`（保持）；补 `allowFileAccess=false`。
- 日志脱敏：账号、密码、Cookie、token 一律不进 AppLog 与同步日志。
- 数据库：确认账号会话（cookie / token）落盘是否加密，不能明文躺 `eh.db`。
- 同步：WebDAV 上传的 ops 日志是否带标题等敏感内容，必要时脱敏。
2. **体验打磨**：全 App 动效丝滑（转场短、跟手、无白闪）、冷启动耗时、大列表滚动帧率、图片加载与预览替换。
3. **内容源扩展**：在五站基础上按需接入新站，一律先实地看站点分类结构再动手。
4. **发版体系**：正式签名 + 版本号 + 应用内检查更新（指向新仓库）+ 更新说明；是否上架/走自建分发由用户定。
5. **文档与交接**：每晚日报、每周交接记录，保证换人换天能接上。

## 4. 卡住 / 等用户

- WebDAV 真实服务端（地址 + 账号），没有就只能用本地 python 测试服务。
- iPad 真机（iOS 深水区验证）。
- 是否要上架分发（影响签名、包名、素材、隐私声明）。
- 哔咔收藏接口若确认已下线，是否接受用「本地收藏」替代网络收藏。

## 5. 已知未验（明细在 `docs/ACCEPTANCE.md`）

6 条「代码有、缺证据」：计数口径、收藏互转实录、日志压实数据量、双机并发、多选态两条。
1 条「受账号限制」：picacg 早期真实登录（今晚已补上，待更新）。


---

## 12-12 夜（1.0.79）· 用户点的三条 UX 重排

**用户原话**：抽屉里下拉换源不顺滑；搜索栏要合并、要人性化丝滑；账号不要挂在搜索栏里，搜索栏要极简但功能全面，参考 PicaComic。

**做了什么**（`main` = `650ac98`，包 `out/HentaiWorld-1.0.79-10079.apk`）
1. 源切换从抽屉折叠胶囊改成**内容页顶部常驻源标签条**（`ui/main/SourceTabStrip.kt`）：六源横排可左右滑、当前源底色+色点、140ms 底色渐变、无涟漪无交叉淡化；只写 `Settings.contentSource`，靠 NavHost 重建落页，不再多调一次 navigate。
2. 搜索条收极简：折叠态只剩汉堡+提示词；账号头像从 EH 列表、合并收藏页、nhentai 列表、禁漫列表全部摘掉，挪到**抽屉左下角**（齿轮旁，进「账号」页）。刷新/日期/域名这些页面功能保留；书签（快速搜索）挪到展开态（新增 `expandedTrailing` 插槽）。
3. 「换源重搜」升级成**全源搜索**：结果页默认五源并发各取一页、按源分段（段头写条数/搜索中/失败可重试），点源 chip 收窄单源。`SourceResearchViewModel` 改成每源一个 job，避免并发互相取消。

**验证**
- 冒烟 10 步在 **release 包**全过：`out/qa-smoke/20261212-004338`（S05 判据按新 IA 重写，`tools/qa-smoke.sh` 增加 `tap_source_tab` 左右交替滑）
- 真机（5560）手点：标签条切禁漫/回 E、横滑找源、抽屉头像进账号页、全源搜索「love」五段并列、哔咔未登录给登录提示
- 单测 473 条 0 失败；`spotlessCheck`、`lintRelease` 通过；`650ac98` CI success，Release workflow success

**还差 / 未做**
- 合并搜索无「全源结果统一排序」，只有分段；分页只有单源视图有（聚合视图每源一页）
- 标签条没有长按/双击手势（比如长按切默认源）
- 合并历史/收藏仍无搜索与批量清除（老条目）


---

## 12-12 白天（用户加急"现在就开工"）· 连页滑切 + 搜索合并 + 抽屉定版

**用户原话**：点标签不该是"新开一面"，要连在一起、滑过去；在 E 站往下滑标签还钉在原地（bug）；搜索栏右上角不要留按钮；搜索照 PicaComic，点搜索直接搜全部源，不用先挑站；抽屉切站后逻辑混乱。

**做了什么**（`main` = 见当日最后一次提交）
1. **六站连页滑切**（`ui/main/SourcePager.kt` + `SourcePagerScreen`）：HorizontalPager 把六个源的列表页装成一页，点标签 `animateScrollToPage` 滑过去、手指左右滑也换站；各页数据挂在该导航项的 ViewModel 上，页面回收不丢；只组合当前页（六个整页同时组合会 ANR）。MainActivity 图起点固定成这一页，切源不再重建 NavHost。
2. **搜索合并**：六个列表页的 onApplySearch 统一走 `openUnifiedSearch()`，输完直接进「全部源」结果页；五源并发各取一页、按源分段、点 chip 收窄单源；禁漫因为 `ResearchSource` 在 core（牵动 iOS 穷尽 when）没进枚举，改为 app 侧 `JmSearchState` 单独取一段，同样并入结果页。E 站设了分类/语言/高级过滤时仍在站内搜，不废高级搜索。
3. **搜索栏一个按钮不留**：折叠态只有汉堡 + 提示词；刷新/日期/域名/换源/书签全部移到展开态（`expandedTrailing`）或抽屉。展开态补了一个「去搜」箭头（部分输入法不回车交回）。
4. **抽屉定版**：固定为 全部收藏 / 历史 / 下载 / 更多 + 左下角账号与齿轮；各站二级页（订阅、热门、榜单、标签、站内收藏）收进「更多」清单，不随源变。
5. **顶栏跟随滚动**：六个源统一，离开列表顶部就收起（搜索条+标签条一整块滑出，带不透明底色），滚回顶部才露出。方向判据在快速甩动时会被回弹带偏，故意不用。

**验证**
- 冒烟 13 步（质检的脚本）：见当日最后一次运行结果；判据 S11 按"离开顶部收起、回顶部出现"对齐。
- 真机手点（5554）：点标签 E→禁漫→哔咔、左右滑 nhentai→hitomi、禁漫页搜 love 进全源结果页（E 25 条 + 后续分段）、抽屉「更多」按站分组、E 站下滑收起/回顶部露出。
- 单测 480 条 0 失败（含仓库 LocalMirror、渔夫 SourceSearchApi 的 7 条）。

**修掉的真 bug（别人报的）**
- `db.query(sql,args)` 在 KMP Room 驱动上必抛，合并历史页 E 站那段一直是空的（异常被源级 try/catch 吞了）。仓库定位，已合。
- 下拉刷新 `isRefreshing` 绑 `vm.loading` 时，某源卡在加载中会让 PullToRefreshBox 吞掉所有竖向手势（连上滑都不响应）。改成"用户真拉过才转"。

**还差 / 未做**
- 禁漫没进 `ResearchSource` 枚举（iOS 停工，不动 core 共享面）；它在聚合页是单独一段。
- 聚合结果每源只有第一页，翻页要进单源视图。
- 行左滑快捷条改成 400ms 长按（皮匠规范）；列表页本来就没左滑，暂未涉及。
