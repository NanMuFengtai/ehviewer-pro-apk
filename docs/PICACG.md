# picacg（哔咔）内容源调研

状态：**调研，未实现**。实现前需要两件事拍板：账号（见 §9）、章节模型要不要动 core 契约（见 §3.5）。
调研日期：2026-12-06。代码依据：`D:\dev\PicaComic\lib\network\picacg_network\`（methods/headers/models）。
线上探测：本机直连 + 7890 代理都做了，样本见 §8。

## 0. 一句话

picacg 是**纯 API、必须登录**的源：不登录所有接口一律 401，连列表和详情都拿不到；
协议好写（一套 HMAC 签名 + JSON），难点在账号、章节模型（一本书多话）和风控，不在解析。

## 1. 协议

### 1.1 地址与公共头

```
Base:  https://picaapi.picacomic.com
Accept: application/vnd.picacomic.com.v1+json
api-key: C69BAF41DA5ABD1FFEDC6D2FEA56B        # 公开常量，所有客户端一样
app-version: 2.2.1.3.3.4
app-build-version: 45
app-platform: android
app-channel: 1 | 2 | 3                        # 「分流」，客户端设置项，默认 3
app-uuid: defaultUuid                         # PicaComic 写死
image-quality: low | middle | high | original # 影响列表封面和正文页的分辨率
user-agent: okhttp/3.8.1
version: v1.4.1
Host: picaapi.picacomic.com
Content-Type: application/json; charset=UTF-8
authorization: <token>                        # 登录后拿到的 JWT
```

### 1.2 签名

每个请求都要带 `time`（秒级 unix 时间戳）、`nonce`（32 位十六进制，PicaComic 用 uuid v1 去掉横线）和 `signature`：

```
signature = HMAC-SHA256(
    key   = "~d}$Q7$eIni=V)9\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn",
    msg   = (path + time + nonce + method + apiKey).lowercase()
).hex()
```

- `path` 是**去掉域名后的整段，包含 query**：`comics?page=1&s=dd`、`comics/advanced-search?page=2`。
- `method` 大写。签名整串小写化（`key.toLowerCase()`），所以 `path` 里的大小写不影响结果。
- **POST 的 body 不参与签名**，只签 path/query。
- 常量在 `lib/network/picacg_network/headers.dart`，是客户端写死的，不是每台设备一份。

### 1.3 实测的状态码与错误码

| 情况 | HTTP | body |
| --- | --- | --- |
| 正常 | 200 | `{"code":200,"message":"success","data":{...}}` |
| 没登录 / token 无效 | 401 | `{"code":401,"error":"1005","message":"unauthorized"}` |
| **签名算错** | **200** | `{"code":200,"message":"success"}` —— **没有 data** |
| 时间戳超出窗口 | 400 | `{"code":400,"error":"1029","message":"time is not sync"}` |
| 参数/凭证不对 | 400 | `{"code":400,"error":"1004","message":"invalid email or password"}` 等 |

两个坑：

1. **签名错不报错**，回一个 200 的裸 `{"code":200,"message":"success"}`。客户端必须判「200 但没有 `data`」为签名/版本错误，否则会解析成空列表，看起来像「没结果」。
2. **time 必须跟服务器同步**。实测 ±180s 可用，±300s 直接 `1029`。设备时间不准时要先对齐（可以用响应的 `Date` 头或首包校正一次）。

### 1.4 分页

统一 `?page=N`（**从 1 开始**），列表类响应带总数：

```json
{"data": {"comics": {"docs": [...], "total": 1234, "limit": 20, "page": 1, "pages": 62}}}
```

`pages` 是总页数，`docs` 是本页。没有 cursor，没有 `hasMore`，按 `page < pages` 判断。

## 2. 鉴权

### 2.1 必须登录（已实测）

- 服务端：所有业务接口在没带 `authorization` 或 token 无效时返回 **401 / 1005**，包括 `/comics`、`/comics/{id}`、`/categories`。游客只能到 `/auth/sign-in`、`/auth/register`。
- 客户端：PicaComic 自己也在 `get()`/`post()` 开头拦一道——`token == ""` 直接返回「未登录」，不发请求。两边口径一致。

**结论：没有游客浏览，实现和验证都必须有账号。** 没有「匿名 token」这种后门（`/auth/sign-in` 不带凭证返回 `1004 validation error`），转发服务器（PicaComic 的 settings[3]）也还是要 token，而且那个开关在客户端里已经没人用了。

### 2.2 登录

```
POST /auth/sign-in    {"email": "...", "password": "..."}
→ 200 {"data": {"token": "<jwt>"}}
→ 400 {"error":"1004","message":"invalid email or password"}
```

- 账号是**邮箱 + 密码**，没有验证码、没有二次验证（至少接口层没看到）。
- 注册是 `POST /auth/register`，要求三组密保问题 + 生日 + 性别，说明风控主要卡在注册，不在登录。

### 2.3 token 生命周期与刷新

- 返回的是 JWT，**没有 refresh 接口**。PicaComic 的做法：任何接口 401 就用本地存的邮箱+密码重新 `sign-in` 一次，成功则重放原请求，失败则让用户重登。
- **本项目的实现**（`PicacgSession` + `PicacgAuthedHttp`）：
  - token 只在内存里，进程死掉就没了；密码 AES-GCM 加密后存 DataStore（AndroidKeyStore 管密钥，和 WebDAV 密码同一套做法），只给重登用；
  - 冷启动调 `restore()` 用存的密码自动登一次；
  - 401 由传输层 wrapper 捕获，`refresh()` 重登成功后**只换 `authorization` 头重放一次**——签名不覆盖 authorization，不用重算；
  - 重登失败就清 token 并**拉闸**（`reloginDisabled`），不再用同一个密码反复撞，等用户重新登录才解除；
  - 1029（时间不同步）不从登录里重试，直接冒给 UI 提示校准时间。
- JWT 里的 `exp` 多久，光看代码看不出来；要账号实测才知道（登录一次解码 payload 即可）。

### 2.4 风控 / 封号

- `app-uuid` 是写死的 `defaultUuid`，等于所有 PicaComic 用户共享一个设备 id；我们如果照抄，摸不清服务端是按 uuid 还是按账号限流，**建议自己生成一个随机 uuid 持久化**，别和别的客户端撞。
- 有「打卡」（`POST /users/punch-in`）、等级、经验这些运营逻辑，说明账号是有状态、会被运营的；高频请求可能降权。
- 没看到 CAPTCHA；`app-channel`（分流）不对可能连到不同的后端集群，功能表现可能不一样。

## 3. 数据模型映射

### 3.1 列表（`/comics`、`/comics/advanced-search`、`/comics/leaderboard`）

```json
{
  "_id": "5f1e...", "title": "...", "author": "...",
  "likesCount": 1234, "pagesCount": 32,
  "tags": ["..."], "categories": ["..."],
  "thumb": {"fileServer": "https://storage1.picacomic.com", "path": "thumbnails/xxx.jpg"},
  "updated_at": "2026-12-01T..."
}
```

→ `SourceGallery`：

| SourceGallery | picacg |
| --- | --- |
| `id` | `_id`（24 位 hex 字符串，**不是数字**，core 的 id 本来就是 String） |
| `title` | `title` |
| `subtitle` | `author` |
| `cover` | `thumb.fileServer + "/static/" + thumb.path` |
| `pageCount` | `pagesCount`（**整本**总页数，不是一话的） |
| `language` | 无（中文站），可以留空；或者用 `categories` 的中文标识 |
| `tags` | `tags + categories`，`SourceTag("tag", x)` / `SourceTag("category", x)` |
| `kind` | 无（都是漫画） |

### 3.2 详情

```
GET /comics/{id}                → data.comic（标题/简介/作者/汉化组/分类/标签/点赞/收藏态/pagesCount/epsCount/updated_at）
GET /comics/{id}/eps?page=N     → data.eps.docs[]（每话只有 title，没有页数）
GET /comics/{id}/order/{order}/pages?page=N → data.pages.docs[].media{fileServer,path}
GET /comics/{id}/recommendation → 相关推荐（同作者/同标签）
GET /collections                → 「本子母 / 本子妹」两组推荐
```

→ `SourceGalleryDetail`：gallery 用 `comics/{id}` 的数据；artists = `[author]`；groups = `[chineseTeam]`；
parodies/characters 为空；tags 见上；relatedIds = recommendation 的 `_id` 列表。

### 3.3 「话」是这个源的核心复杂度

picacg 是**一本书多话**（`epsCount`），每话有自己的页表。现在 core 的 `SourceGalleryDetail.pages` 只能表达「一本书 = 一串页」，
JM 站（禁漫）是同一个问题，Pro 的解法是 app 私有：`ReaderScreenArgs.Jm(albumId, chapterId)`，详情页列章节、点哪话读哪话。

picacg 建议照 JM 办，不要发明第三套。有两条路：

- **A（推荐）**：core 契约加 `chapters`。`SourceGalleryDetail` 加一个 `chapters: List<SourceChapter>(id, title, order)` 字段，
  hitomi/nhentai 留空；`detail(id, chapter=null)` 返回默认话的 pages，`detail(id, chapter)` 返回指定话。
  Android 详情页和 iOS 详情页各加一个章节入口，阅读器参数改成 `(sourceId, galleryId, chapterId)`。
  好处：多源一套逻辑，JM 以后也能收编进 core。
- **B**：picacg 走 app 私有实现（和 JM 一样），自己定义 args 和加载器，core 不接。
  好处：不动契约、最快出东西；坏处：iOS 要重写一遍，换源重搜也接不上（换源重搜只认 core 源）。

我倾向 A，但 A 是 core 契约变更，要码匠点头。

### 3.4 阅读器

- 页表必须**按话**拉，一话可能几十页，接口一次 20 条左右 → 一话要 1–3 次请求，可接受。
- 图片 URL 直接给，不需要 Referer/登录头（PicaComic 直接交给图片库；待账号实测确认）。
- 没有打乱/加密（不像 JM 的 scramble_id）。

### 3.5 不支持的能力

- 没有「标签浏览」独立入口，只有 `comics?c=<category>&s=<sort>`（按分类）和 `comics/advanced-search`（按关键词）。
  `SourceCapability.TAG_BROWSE` 可以先不声明，标签点击走搜索。
- 有随机（`/comics/random`）、排行榜（`tt=H24|D7|D30`）、收藏、评论；没有订阅/追更。

## 4. 图片

- 域名来自响应里的 `fileServer`（社区见到的形如 `https://storage1.picacomic.com`、`https://storage-b.picacomic.com`），
  拼 `fileServer + "/static/" + path`。**不要在代码里写死图床**，跟着响应用。
- 没有 Referer / token 要求（PicaComic 走普通图片库），待账号实测确认。
- `image-quality` 头会改变服务端返回的 `media.path`（低/中/高/原图 四档），设置页给它四个选项即可；
  下载/缓存要按「画质 + path」做 key，否则换画质会命中旧缓存。
- 不是分片加载，没有 DRM。

## 5. 内容分级与设置页

PicaComic 的 picacg 设置只有四项，都可以照搬：

| 设置 | 值 | 落点 |
| --- | --- | --- |
| 分流（app-channel） | 1 / 2 / 3（默认 3） | 请求头；改了要重建源实例 |
| 图片质量（image-quality） | 低/中/高/原图（默认原图） | 请求头 |
| 搜索与分类排序 | dd 新到旧 / da 旧到新 / ld 最多喜欢 / vd 最多指名 | 查询参数 `s` |
| 收藏排序 | 新到旧 / 旧到新 | 收藏接口的 `s` |

分类是服务端给的 `/categories`（带中文名和封面），不做本地枚举。

## 6. 风险

1. **签名常量与版本号绑死**：`api-key`/`app-version`/`app-build-version` 都可能随客户端更新变化，服务端也可能卡最低版本。
   实测 2026-12-06 这套（2.2.1.3.3.4 / 45）仍被接受，但这是会烂的东西，要放进「域名/常量可覆盖」的设置项里。
2. **签名错静默 200**：见 §1.3，解析层必须当错误处理，否则用户看到的是「没有结果」。
3. **必须登录**：新用户第一次进 picacg 会卡在登录，UI 要有明确引导；否则以为源坏了。
4. **密码存储**：为了自动重登必须存密码，按密钥库加密存，别进备份、别进日志。
5. **限流未知**：没有公开文档，也没有 429 样例；先按 1 req/s、并发 2 起步，遇到 401/400 之外的状态码退避。
6. **账号风险**：共用账号会被多端同时在线挤出（PicaComic 就经常要重登）；测试账号别用用户主账号。

## 7. htcomic 是否算已覆盖：**不算，JM 是另一个站**

PicaComic 里是两个独立的源，别混：

| PicaComic 源 | 站点 | 现有 Pro | 结论 |
| --- | --- | --- | --- |
| `jm`（禁漫天堂） | 18comic.vip | **已实现**，`ui/screen/jm` + `JmApi`（列表/详情/章节/评论/收藏/历史/阅读） | 不是 htcomic，但需求里如果指的是「禁漫」，那这块已经做完 |
| `htmanga`（绅士漫画） | **www.wnacg.com**（`lib/base.dart` settings[31] 默认值） | 没有 | **这才是 htcomic**，第一批仍缺这一个 |
| `picacg`（哔咔） | picaapi.picacomic.com | 没有 | 本轮调研对象 |

依据：`lib/comic_source/built_in/ht_manga.dart` 的 `name: '绅士漫画'`、`key: 'htmanga'`，
`lib/network/htmanga_network/htmanga_main_network.dart` 用 `baseUrl = appdata.settings[31]`，
`lib/base.dart:63` 是 `"https://www.wnacg.com"`。而 `jm.dart` 是 `name: '禁漫天堂'`，走的是 AES 加密的移动端接口。

所以：**第一批还剩 picacg 和 绅士漫画（htcomic）两个源。** 另外 Pro 的 JM 是 app 私有实现，既不在 core 源契约里，
也没接换源重搜——要不要收编进 core，是另一个（更大的）话题，建议等 picacg 的章节契约定了再一起看。

## 8. 线上探测记录（2026-12-06，脱敏）

用的就是本文 §1.2 的签名算法，Python 写的探针，没碰任何账号，所有请求都是不登录 / 假凭证。

| # | 请求 | 结果 |
| --- | --- | --- |
| 1 | GET `/comics?page=1&s=dd`，签名对，无 authorization | `401 {"code":401,"error":"1005","message":"unauthorized"}` |
| 2 | 同上，代理 `127.0.0.1:7890` | 同上（直连和代理都能到） |
| 3 | 同上，`authorization: deadbeef` | `401 1005` |
| 4 | 同上，签名故意错（64 位假 hex） | `200 {"code":200,"message":"success"}`，**无 data** |
| 5 | 同上，time 减 180s / 加 180s | `401 1005`（时间通过，卡在授权） |
| 6 | 同上，time 减/加 300s | `400 {"code":400,"error":"1029","message":"time is not sync"}` |
| 7 | POST `/auth/sign-in`，空 body | `400 {"code":400,"error":"1002","message":"validation error"}` |
| 8 | POST `/auth/sign-in`，`{"email":"probe-not-a-real-account@example.com","password":"x"}` | `400 {"code":400,"error":"1004","message":"invalid email or password"}` |
| 9 | GET `/categories` | `401 1005` |
| 10 | GET `/comics/random` | `401 1005` |
| 11 | GET `/comics/leaderboard?tt=H24&ct=VC` | `401 1005` |
| 12 | GET `/comics/{假id}` | `401 1005`（**鉴权先于存在性**，没登录连「不存在」都问不出来） |

没有把任何 token、账号、密码写进文档或日志。

## 9. 卡点：要一个测试账号（录制流程已就绪）

游客浏览已实测否定（§2.1），所以：

- **实现前需要**：一个哔咔测试账号（邮箱 + 密码），走安全卡片录入，我不看明文；
  或者用户自己在真机上登录一次、把 token 交给我（token 会过期，不推荐）。
- 拿到账号后能一次性确认的：JWT 有效期、图片要不要头、`fileServer` 域名集合、
  实际限流阈值、`app-channel` 分流差异、章节页表规模。
- 确认之前能做的：签名/分页/错误码这套纯逻辑 + 夹具单测（用本地拼的 JSON），不碰网络。

### 9.1 账号到位后的录制流程（已备好，一条命令）

工具：`tools/picacg-record/record.py`（纯标准库，用法见同目录 README.md）。

```bash
# 1) 先自检签名（不联网，和 PicacgSignerTest 用同一组黄金向量）
python tools/picacg-record/record.py --self-check

# 2) 演练：打印要发的请求与签名头，不联网
PICACG_EMAIL=... PICACG_PASSWORD=... python tools/picacg-record/record.py --dry-run

# 3) 真录：登录一次，依次录分类/最新/分类列表/搜索/详情/章节/页表/推荐/排行/随机
PICACG_EMAIL=... PICACG_PASSWORD=... python tools/picacg-record/record.py

# 4) 校验：录下来的 JSON 必须能被 DTO 解析、能映射成 core 契约
./gradlew :core:common:testAndroidHostTest --tests '*PicacgRecordedFixturesTest*'
```

- 输出 `core/common/src/commonTest/resources/picacg/*.json` + `manifest.json`（记录每个夹具对应的请求）；
- 凭据只从环境变量读，不进命令行、不落盘、不打日志；写完会把内存里的邮箱/密码/token 在输出里 grep 一遍，
  命中一个就报错退出；
- 脱敏：`token` → `RECORDED-TOKEN`，`email` → `redacted@example.invalid`，`uid`/`phone` → `redacted-uid`，
  图片 URL 的 `token`/`signature`/`expires`/`x-amz-*` 等参数值 → `REDACTED`（参数名保留）；
- 没账号时 `--sample` 写一份形状正确的样本（`manifest.source=sample-fake`），让 CI 现在就能跑通解析链；
  真录会覆盖同一批文件，`manifest.source` 变成 `recorded`；
- 录完还要人工确认的三件：JWT `exp` 多久、图片 URL 要不要 Referer/鉴权头、限流阈值（看 `429` 实际出手时机）。

## 10. 落点与进度（2026-12-06）

| 项 | 落点 | 状态 |
| --- | --- | --- |
| 章节契约 | `SourceGalleryDetail.chapters` / `SourceChapter` / `Source.detail(id, chapter)` | **已完成**（码匠批的 A 方案，单独 commit） |
| `SourceHttp.post` | 默认实现抛 `Unsupported`，只有 picacg 用 | **已完成**（加法，老传输层不受影响） |
| `SourceId.PICACG` | — | **已完成** |
| 签名 + 请求层 | `core/common/.../source/picacg/PicacgSigner.kt`、`PicacgApi.kt` | **已完成**，黄金向量单测 |
| 错误码映射 | `PicacgErrors.kt`（401/1005、400/1004、400/1029、签名错 200 无 data） | **已完成** |
| DTO + 分页 + 章节映射 | `PicacgModels.kt`、`PicacgMapper.kt` | **已完成**，夹具单测 |
| 列表/详情/推荐/随机/排行/分类 | `PicacgSource.kt` | **已完成**（用假传输层跑通） |
| 图片 URL + 缓存 key | `PicacgMapper.staticUrl`、`imageCacheKey` | **已完成** |
| 单测 | `core/common/src/commonTest/.../picacg/`（4 个文件） | **40 条全绿** |
| 登录（`signIn`） | core `PicacgSource.signIn` + `PicacgApi.signIn` | **已完成**，3 条单测 |
| 登录态 | app `picacg/PicacgSession.kt`（token 内存、密码密钥库、401 重登一次、失败拉闸） | **已完成**，9 条单测 |
| 401 重放 | app `picacg/PicacgAuthedHttp.kt` | **已完成**，6 条单测 |
| 传输层（GET/POST） | app `picacg/PicacgHttp.kt`（OkHttp，不记日志） | **已完成** |
| Android POST 传输 | 同上 | **已完成** |
| 账号页骨架 | `ui/screen/picacg/PicacgAccountScreen.kt` + 设置入口 `settings_picacg_account` | **已完成** |
| 列表页 | `ui/screen/picacg/PicacgListScreen/ViewModel`（最新/热门/分类/搜索，登录闸门） | **已完成**（假数据走通） |
| 详情页 + 章节列表 | `PicacgDetailScreen/ViewModel` | **已完成**（假数据走通） |
| 阅读器 | `PicacgPageLoader` + `ReaderScreenArgs.Picacg` + 进度按 (gid, chapter) | **已完成**（假数据走通） |
| 站点入口 | 抽屉胶囊加「哔」，导航标「最新 / 热门 / 分类 / 收藏」 | **已完成**（内测后缀已收） |
| 内测假数据 | 曾是 debug 包 + 设置开关的假响应；真账号验通后**整体移除**，`PicacgFake` 只留作单测/iOS 冒烟夹具 | **已移除（2026-12-10）** |
| 列表/详情/章节/设置/阅读器 UI | `ui/screen/picacg/` | 见上，结构已通 |
| 相关推荐卡片 | 详情页底部横向 8 张（`PicacgSource.related` 单独拉一次） | **已完成**（假数据下可点进详情） |
| 会话恢复 | `restoreIfNeeded()`：进源时若有存过账号就自动登一次 | **已完成** |
| 真实响应录制 | `tools/picacg-record/record.py`（签名自检 / 演练 / 录制 / 脱敏自检） | **已完成**，真录待账号 |
| 录制夹具回归 | `core/.../PicacgRecordedFixturesTest.kt` + `resources/picacg/` | **已完成**，6 条全绿（当前为样本夹具） |
| 设备实测（真实接口） | 登录、列表、详情、阅读 | 待账号 |

### 10.1 假数据模式（账号到位前验 UI）

`Settings.picacgFake`（**只在 debug 包生效**，账号页底部开关）打开后：

- 源换成 `PicacgFakeHttp`，按真实响应形状返回列表/详情/章节/页表/分类/相关推荐；
- 图片是本地生成的位图（封面 `fake-image:` + 本地画，正文页本地生成 PNG），**完全不联网**；
- 列表翻页 id 带页码（编号 = `页码 × 100 + 序号`），避免重复 key 崩 Compose；
- **id 是合法的 24 位十六进制**（`"%024x"` 补零，第 1 页第 1 本是 `…0064`），
  所以 `PicacgId.toLongGid` 能过、GID_TEXT 那条链路可以离线验，不再是 `fake-1-0` 那种非法串；
- 详情/推荐的种子从 id 编号反解（`PicacgFake.numberOf`），列表卡片页数和详情页数不再对不上；
- 真机走通：登录闸门 → 假数据列表 → 详情（章节 2 话）→ 阅读器（p1-\*/p2-\* 分话图）→ 退出后章节行显示各自进度。
- 证据：`D:\dev\EhViewerPro-qa\qa-evidence\picacg-ui\`。

**一个设备观察**：这台模拟器留着双页阅读模式（书虫之前测的），在双页下从详情带历史进度打开，阅读器落在的页码和「读到 N 页」对不上（2/12 vs 读到 8 页），单击左缘一次跳了 2→10 页。**单页模式没验**。分话图片（p1-*/p2-*）和章节进度行都是对的，所以问题更像双页 pager 的 `pageToScreen(startPage)` 换算，不是取页/进度存储——需要书虫看一下。

**还没接的一处**：`PicacgRepository.ensureRestored()` 目前只有账号页调用；等 picacg 列表页落地时要在 App 启动/进入源时也调一次，否则冷启动进列表会显示未登录。

**不联网部分的完成度**：签名、错误码、分页、DTO、章节、图片 URL 全部落地并有单测；
`PicacgSource` 用假 `SourceHttp` + 假 `SourceSession` 跑通了 14 条端到端用例（含「没登录不发请求」「200 无 data 当错误」）。

剩下要账号才能做的：跑一遍真实录制（换掉样本夹具）、JWT 有效期、图片是否要头、限流阈值、
以及把内测假数据关掉做真实链路联调（登录 → 列表 → 详情 → 章节 → 阅读）。

录制不是「录完就算」：录完必须跑 `PicacgRecordedFixturesTest`，夹具解析不了就说明真实响应和
DTO 形状对不上，那才是账号到位后最该先看的东西。

## 11. 下载（M4，公共层 M1 合入前先做计划层）

依据 [MULTI-SOURCE-DOWNLOAD.md](MULTI-SOURCE-DOWNLOAD.md) §3.3；码匠拍板四条：**一本一任务**、
目录 `<dirname>/<章节序>-<标题>/` + 阅读器映射、`save_as_cbz` **全局**（不按源分）、M4 归渔夫。

### 11.1 粒度与目录

- **一本一个下载任务**，任务内按 `chapters` 顺序串行下。一话一任务会让下载页出现
  「一本 12 话 → 12 张卡」，多选、批量、导出全乱。
- 目录：`<downloadLocation>/<dirname>/<两位章节序>-<清洗后的标题>/00000001.jpg`。
  - `dirname` = `sanitize("$gid-$title")`，存在 `DOWNLOAD_DIRNAME(site, gid)`；
  - 章节序两位补零（`02-` < `10-`），字符串排序等于阅读顺序；
  - 标题里的 `\ / : * ? " < > |` 和控制字符换 `_`，空白折叠，截到 60 字；
  - **必须落 `downloadLocation`**，不能沿用现在 `PicacgImages` 的 `cacheDir`
    （系统能清、设置里「清除缓存」会连坐）。
- 进度文案：任务级「几/几话 · 几/几页」；章节完成与否由磁盘推断（目录在 + 页数够），
  **不占新表**。真要持久化「哪几话已下」再给 `DOWNLOADS` 加可空列（v27）。

### 11.2 阅读器映射（M4 待做）

`PicacgImages` 现在按 `cacheDir/picacg/<comicId>-<chapter>/<页号>.<ext>` 读缓存。
下载完成后阅读器要**先找下载目录、再回缓存**：拿 `DOWNLOAD_DIRNAME` + 本章的
`dirName` 拼出目录，命中就直接用本地文件。映射是一行，别反过来把下载目录改成
`<comicId>-<chapter>`（目录名对人可读更重要）。

### 11.3 CBZ

`Settings.saveAsCbz` 是**全局开关**，picacg 跟着走：一本一本书一个 CBZ，
多话本按章节顺序把页拼成一册。E 站 `classify` 里那条「文件名 `<gid>.cbz` + STORED +
`00000001.png`」的假设按源放宽由 M1 做，picacg 这边只保证页名沿用 `%08d.ext`。

### 11.4 鉴权与错误

- 任务开始前 `PicacgRepository.restoreIfNeeded()`（冷启动 token 只在内存里）；
- 401/1005：`PicacgAuthedHttp` 重登一次，失败整任务失败并给可读原因；
- 1029（时间不同步）：**不重试**，提示校准系统时间（和登录路径一致）；
- 单章取页失败只跳过该话，记在 `skipped` 里，结束后能告诉用户「缺哪几话」；
  整本一页都取不到才判整任务失败。

### 11.5 id 与主键：`GID` 取 60 bit 前缀 + `GID_TEXT` 存完整 id（v27，已批准）

`DOWNLOADS` / `GALLERIES` / `PROGRESS` 的主键都是 `(SITE, GID: Long)`，
而 picacg 的 `comic.id` 是 `5f7a1b2c…` 这种 24 位十六进制字符串，装不进 Long。
码匠批的方案（**已实现**）：

- `GID` = 完整 id 的**前 15 位十六进制**（60 bit，落在正数区间）；
- `GID_TEXT` = 完整 id，三张表各加一列（可空，Room v27，E 站旧行全是 NULL）；
- **`GID_TEXT` 是事实来源**：下载页跳详情、发请求都读它；`GID` 只用来做键；
- 碰撞概率 2^-60（同站两本前 15 位相同），真撞了 `GID_TEXT` 也能区分；
- 换算在 core：`PicacgId.toLongGid(galleryId)` / `isValid` / `prefixOf`，
  非法 id 直接抛 `SourceException.Parse`，**不许**把 0 当 gid 写进表（那种行会跟别人的下载打架）。

迁移语句：`MIGRATION_26_27_STATEMENTS`（三条 `ALTER TABLE ADD COLUMN`），
注册在 `EhDB.openDatabase()`。读取侧规则：`gidText ?: gid.toString()`。

### 11.6 现状（本轮）

- `app/.../picacg/PicacgDownloader.kt`：**计划层完成**——`plan(galleryId)` 先一次不带 chapter 的
  `detail`（拿章节表 + 第 1 话页），再逐话 `detail(id, order)`，返回
  `PicacgDownloadPlan(galleryId, title, chapters[order/id/title/dirName/pages], skipped)`。
- 单测 `PicacgDownloaderTest` 6 条（fake http + 内测假数据）：章节顺序、章节间不串页、
  单章失败可跳过且原因可读、整本失败抛异常、未登录给登录提示、目录名可排序且无非法字符。
- M1 合入后：把 `plan()` 的返回换成 `SourceDownloader` 的 `DownloadPlan`，取页逻辑不动。
- **多打的推荐请求已省掉**：`Source.detail` 加了 `includeRelated: Boolean = true`（契约加法，
  hitomi/htmanga/nhentai 保持默认行为），下载取页传 `false`，一本 12 话少 12 次 `/recommendation`。
- 未做：落盘/CBZ/进度写库/阅读器映射/真实链路联调（账号未到）。

### 11.7 v27 迁移与测试

- 实体加列：`GalleryEntity.gidText`、`DownloadEntity.gidText`、`ProgressInfo.gidText`（都放在**最后**，
  因为 `ALTER TABLE ADD COLUMN` 只能追加，Room 的 schema 校验按声明顺序比）；
- `DownloadRow` / `DownloadsDao.rows()` 带上 `GID_TEXT`；`DownloadInfo.gidText` 给 UI 用
  （`GalleryInfo` 接口不认识这一列，单独暴露一个属性）；
- 测试：`PicacgIdTest` 7 条（大小写、只取前 15 位、非法串、全 0、前缀补零、碰撞面）、
  `Migration26to27Test` 5 条（空库列定义、E 站旧行为 NULL、picacg 行写入读回、FTS 仍可检索、外键仍生效）。

---

## 分话下载（2026-12-07，`feat/picacg-download`）

详情页章节行现在是三态：**下载** / **已下载 x/y 页**（下了一半，点了继续）/ **已下载 N 页**（整话下完，点了弹删除确认）。

### 为什么要有「一次性选择」这个中间层

跑任务的是 `SourceDownloadRunner`，它只认 `(SITE, GID)` 那条下载记录，调取页器时固定传 `chapter = null`；
`DOWNLOADS` 表也没有章节列（加列是数据层的事，不该为一个按钮动 schema）。

所以单话选择放在进程内的 `PicacgChapterRequest`（`ConcurrentHashMap`，键是完整 id 小写），
`PicacgDownloader.plan()` 在 `chapter == null` 时去读它。`DownloadService` 没有独立 process，服务里读到的是同一个对象。

两条约定：**整本下载前必须 clear**（否则会接着上一话）；**任务结束不自动清**——
runner 整本失败后会重新 `plan()` 一次（PLAN_REFRESH），清早了那次刷新就退回整本。

### 计划层跳过已下完的话

`PicacgDownloader` 多了一个可注入的 `completedChapters: suspend (String) -> Set<String>`
（默认查本地目录，单测注入假实现）。判据是**整话每一页的文件都在**：

- 整本点第二次 → 已下完的话不在计划里，不重下；
- 单话点第二次 → 空计划，runner 直接结算完成，不报错；
- 下了一半 → 不在集合里，照常下发页表续传。

### 下载页的「P」按整本口径

分话下载时单次任务的 `total` 只是那一话，`DownloadManager.finishCurrent` 直接写回
`info.pages` 会变成「2 話 · 12P」——库里明明 24 页。所以结算时对 picacg 再取一次
`PicacgDownloads.bookPageTotal()`（各话清单页数之和），取 `max(本次 total, 整本)`。
这段只在 `DownloadManager` 里、并且用 `site == PICACG` 圈住：其它源一次任务就是整本，不需要。

删除某一话时也把剩余页数写回 `GALLERIES.PAGES`，否则卡片还显示删之前的数。

### 删掉一话之后卡片怎么变（2026-12-07 补）

删完一话立刻刷新，不等下一次任务：`PicacgDownloads.deleteChapter` 走
`DownloadManager.refreshPageTotal(site, gid)`，也就是任务结束那一条路——
改 `info.pages` → 写 `GALLERIES.PAGES` → `notifyFlow` 通知。卡片那边
`pagesNow = updatedDownloadInfo(info) { pages }` 从同一个 flow 读，页数一变，
`produceState` 的 key 跟着变、章节摘要重扫。

设备实录（5556，两话本）：下载两话 → 卡片 `2 話 · 24P`；在详情页删掉第 2 话 →
回到下载页就是 `1 話 · 12P`，没重启、没等任务。

处置规则抽成了纯函数 `picacgChapterDeleteOutcome(leftChapters)`：

| 剩余话数 | 结果 |
|---|---|
| ≥ 1 | 重算整本页数写回并刷新卡片 |
| 0（含扫描失败拿到 -1） | **整条下载记录撤掉**（`deleteDownload(..., deleteFiles = true)`） |

不留「0 页的空记录」：卡片点进去是空目录、阅读器也打不开，比「没下载过」更让人以为坏了。

### 单话本（没有章节表）

假数据里放了一本**没有 eps 章节表**的书（编号 101，列表第 1 页第 2 本「冬の温泉」），
只改假响应、不动真接口。设备实测：详情页没有「章節」区、整本下载后卡片 `1 話 · 12P`、
阅读器 `1/12`。单测 `fakeProvidesARealSingleChapterBook` 同时盯着别的编号还是两话。

### 已知限制

- 同一本同时点两个不同的话：只有最后一个选择生效（一本一任务）。
- 删到一话不剩时整条记录撤掉，此时下载页就没有这本书了（不是显示 0 页）。

---

## 换源重搜接哔咔（2026-12-07，`feat/picacg-download`）

研究页从四个 chip（E / N / H / 漫）变成五个，多的那个是「哔」。

### 规则都在 core，app 只接一层

`core/common/.../source/search/QueryMapping.kt`：

| 输入 | 哔咔的处理 |
|---|---|
| `巨乳` | 原样直传 |
| `female:巨乳` | 降级成裸词 `巨乳`，提示「哔咔不支持 female: 语法，已按关键词「巨乳」搜索」 |
| `language:chinese` | **判不支持**：「哔咔没有 language: 过滤，换 E 或 H 试试」 |
| `巨乳 -ahegao` | **判不支持**：「哔咔不支持 -排除，换 E 或 H 试试」 |
| 纯数字编号（从别的源换过来） | 判不支持：编号只在原站有效 |

「不支持」在**发请求之前**就返回，页面显示一句解释、不放空列表——不然用户会以为「哔咔没有这本」。

app 侧只有三处：`ResearchSource.siteKey` 多一个分支、`open()` 跳 `PicacgDetailScreenDestination(name)`、
卡片封面走现有的 `PicacgImage`（这样内测假数据 `fake-image:` 也出图）。列表本身调
`PicacgRepository.source().list(SourceQuery(SEARCH, ...))`，和哔咔列表页同一个源、同一套解析。

### 设备实录（5556，内测假数据）

- 五个 chip：`E / N / H / 漫 / 哔`；
- `female:a` → 哔：顶部「哔咔不支持 female: 语法，已按关键词「a」搜索」+ 假数据三本卡片（带「哔」角标）；
- `language:chinese` → 哔：「哔咔没有 language: 过滤，换 E 或 H 试试」，没有列表；
- 五站互切：nhentai / 绅士漫画 / 哔咔 各自显示自己的文案与标题（hitomi 原文直传，没有提示）。

截图 `qa-evidence/picacg-ui/33-research-picacg-degrade.png`、`34-research-picacg-language.png`。

### 注意

哔咔搜索**必须登录**（没登录 401），页面会显示「去登录」那句；内测假数据模式下不需要账号。

---

## 网络收藏（2026-12-07，`feat/picacg-download`）

哔咔补上了网络收藏，和本地收藏是**两条独立的轴**（25 版起的语义，和 E 站一致）。

### 接口形状（先用假 HTTP 钉住）

| 动作 | 请求 | 说明 |
|---|---|---|
| 加入 | `POST comics/<id>/favorite` | 幂等，重复收藏不报错 |
| 移出 | `POST comics/<id>/unfavorite` | 和加入是**两个不同路径**，不是一个布尔参数 |
| 查状态 | `GET comics/<id>` 的 `isFavourite` | 详情页打开时读一次 |
| 我的收藏 | `GET users/favorites?page=N&s=dd` | 分页，复用列表页的解析 |

写法和 PicaComic 的 `picacg_network` 对齐；**真账号没验过**，所以形状全靠
`PicacgFavoritesTest` 的 7 条假 HTTP 单测钉住（方法、路径、签名头、`{}` 表单体）。

错误映射直接用现有的 `PicacgErrors`：未登录 / token 失效是信封 `code=1005`（不是 HTTP 401），
映射成 `SourceException.Unauthorized`；**服务端 HTTP 200 但信封 code≠200 也算失败**，
这条不处理就会出现「界面显示收藏成功、其实没收藏」。

### 未登录不发请求

`PicacgSource.setFavorite/favoriteState/favorites` 都先 `requireSignedIn()`，
未登录直接抛 Unauthorized，一个请求都不发（单测 `signedOutDoesNotSendRequest` 断言 `calls.isEmpty()`）。
UI 据此把「网络收藏」那行置灰并写一句「哔咔网络收藏需要登录，当前只切换本地收藏」。

### 详情页菜单

顶栏「收藏 / 已收藏」→ 弹菜单：

- 「本地收藏」：走 `EhDB.putLocalFavorites/removeLocalFavorites`（和别的站点同一套表）；
- 「加入网络收藏 / 移出网络收藏 ✓」：走 core 的 `setFavorite`；
- 未登录：网络那行禁用 + 说明。

按钮文案是两条轴任一为真就显示「已收藏」。

### 内测假数据（有状态）

`PicacgFake` 现在维护一份「我的收藏」集合：收藏/取消会真的改它，`comicJson` 的 `isFavourite`
跟着变，`users/favorites` 返回分页列表。所以「收藏完再进详情还是已收藏」能验出来
（无状态假数据会把这种 bug 藏住）。另外有个 `failFavorite` 开关，打开后收藏接口回 `code=1005`，
用来验失败分支。

设备实录（5556，内测假数据）：进详情 → 收藏 → 「加入网络收藏」→ 点完菜单变「移出网络收藏 ✓」
→ 重进详情顶栏是「已收藏」→ 再点「移出」回落「加入网络收藏」。
截图 `qa-evidence/picacg-ui/35-picacg-fav-menu.png`、`36-picacg-fav-removed.png`。

### 已知限制

- **App 里还没有「哔咔网络收藏页」**：core 的 `favorites(page)` 已经实现并有单测，
  但抽屉里没有对应入口（要新增一个列表页 + 一个字符串资源）。这轮只做菜单，
  所以「收藏页能列出」这条没兑现，下一轮补。
- 未登录置灰只做了代码路径 + 单测；设备上内测假数据恒为「已登录」，没造出未登录现场。
- 真接口等账号：路径、方法、错误码都按 PicaComic 的写法来，账号到位要逐条复验（尤其 `/unfavorite`）。

---

## 网络收藏列表页（2026-12-07 补，`feat/picacg-download`）

复用 `PicacgListScreen` 加了一个 `favorites` 模式（`PICACG_MODE_FAVORITES`）：

- 数据走 core 的 `favorites(page)`，分页、空态、失败重试都沿用列表页那套；
- 空态文案是「还没有网络收藏 / 在详情页点「收藏 → 加入网络收藏」，这里就会列出来」；
- 未登录整页显示「哔咔需要登录」，**不发请求**；
- 抽屉入口「收藏」**只在已登录（或内测假数据已登录）时出现**——没登录点进去只能看到一句「去登录」，不如不显示。

### 「取消收藏后返回，那一条要消失」

`onResume` 的规则抽成了纯函数 `picacgShouldReloadOnResume(mode, signedIn, loginChanged)`：

| 情况 | 重拉 |
|---|---|
| 收藏模式（登录态没变） | ✅ |
| 最新 / 热门 / 分类（登录态没变） | ❌ 免得白刷还把滚动位置顶掉 |
| 登录态由未登录变已登录 | ✅（任何模式） |
| 未登录 | ❌ 不发请求 |

以前收藏列表和其它模式共用一个 `onResume`，登录态没变就直接 return，所以「在详情页取消收藏 → 返回列表，那本还在」。

设备实录（5556，内测假数据）：空态 → 详情加入网络收藏 → 回收藏页那本出现 → 从收藏页进详情移出 → 返回变回空态。
截图 `qa-evidence/picacg-ui/37-picacg-fav-empty.png`、`38-picacg-fav-list.png`、`39-picacg-fav-after-remove.png`。

### 「模拟未登录」开关（设备上验置灰的唯一办法）

假会话恒为已登录，所以「网络收藏项置灰」在假数据模式下永远看不到。`PicacgFake.signedOut` 解决了这个：

- 打开后 `PicacgFakeSession.signedIn = false`；
- 业务请求（`comics*` / `users/*` / `categories`）回信封 `code=1005`，和真服务端一致；
- 入口在账号页「内测假数据」下方，一个「模拟未登录」chip（只在假数据开着时出现）；
- 是内存开关，重启 App 自动恢复成已登录。

设备实录：打开后详情页收藏菜单变成「网络收藏（需登录）」+「哔咔网络收藏需要登录，当前只切换本地收藏」，
抽屉里的「收藏」同时消失。截图 `40-picacg-fav-signedout.png`。

### 一个假数据的坑（值得记）

`users/favorites` 一开始直接返回一页固定假数据，于是「取消收藏后列表里那本还在」——
界面看着正常，其实列表根本没按收藏过滤，典型的假绿。现在 `favoritesBody()` 只返回
`favorites` 集合里的 id，空集合就是空 `docs`（`pages=0`）。

### 已知差异：下载目录名

- **Android**：目录名用 `GID`（60 bit 前缀）的十进制，如 `26843545600-测试本·図書館の静寂`；
- **iOS**：用完整 24 位十六进制的字符串，如 `000000650000000000000000-测试本·冬の温泉`。

两边各自只读自己写出来的目录，不影响功能，也**不要去「统一」**——统一等于给已下载的用户换目录，
反而读不到旧文件。这条当已知差异记着，报告里别当 bug。

---

## 抽屉里的下载入口（2026-12-07，`feat/picacg-download`）

在此之前下载页入口只挂在 **E 站**抽屉里：哔咔/hitomi/绅士漫画下完东西，在自己的抽屉里
找不到下载页——功能在、入口没有。质检连着两轮卡在「下完看卡片」这一步。

现在 `picacg` / `hitomi` / `htmanga` 三个站点抽屉都有「下载」，指向**同一个**
`DownloadsScreenDestination`（不各造一个页面）；下载页内部仍然按当前站点隔离，
行为没变。nhentai 保留自己的 `NhentaiDownloadsScreenDestination`（另一套数据），没动。

`DrawerDownloadsEntryTest` 4 条钉住入口本身：

- 四个站点（E / 哔 / hitomi / 绅士漫画）都有共用下载入口；
- nhentai 仍用自己的那个，且**没有**混进共用入口；
- 哔咔的「收藏」随登录态出现/消失，但「下载」**不依赖登录**（没登录也能看自己下过什么）；
- 每个站点的「设置」始终在最后。

设备实录（5556）：哔站抽屉「最新/热门/分类/**下载**/收藏/设置」→ 点下载 → 两张 picacg 卡片
`1 話 · 12P`；hitomi 抽屉「hitomi/热门/**下载**/设置」；绅士漫画抽屉「绅士漫画/**下载**/设置」。
截图 `qa-evidence/picacg-ui/41-picacg-drawer-downloads.png`。

顺带记一条代价：为了让单测能直接调 `navItemsOf`，把 `navItemsOf` 和 `DrawerEntry`
从 `private` 放到 `internal`（同模块可见，不进公开 API）。比再写一份「抽屉项清单」当测试替身更稳——
两份清单迟早漂。

---

## 抽屉「下载」入口的徽标（2026-12-07，`feat/picacg-download`）

三个多源站点和 E 站共用同一个下载页，徽标规则也只留一份（`DownloadDrawerBadge.kt`）：

| 情况 | 显示 |
|---|---|
| 有任务在进行中（`STATE_DOWNLOAD` 或排队 `STATE_WAIT`） | `N 下载中` |
| 没有进行中、但有历史任务 | 总数（`3`） |
| 一条都没有 | **不显示**（挂个 0 比不显示更吵） |

只数**当前站点**：抽屉是按站点切的，在哔咔抽屉里看到 hitomi 的下载数会莫名其妙，
和下载页「按站点隔离」也一致。

入口本身也收成一个工厂 `downloadDrawerEntry()`，E 站和三个站点都调它——
以前是各站数组里各写一行，加徽标时就会漏掉某站（单测 `everyDownloadsEntryUsesTheSameFactory` 钉住）。

### 一个差点把自己绊住的坑：`DownloadManager` 不能在主线程碰

`DownloadManager` 的 object 初始化里有 `runAssertingNotMainThread { ... }`，
而 `checkNotMainThread()` 是 `check(!isMainThread)`——**在组合（主线程）里第一次触碰它就会抛
`ExceptionInInitializerError`**，此后对该类的每次访问都是 `NoClassDefFoundError`。

所以徽标的计算必须整个搬到后台，**连 `isInitialized` 这个布尔都不能在主线程读**：

```kotlin
value = runCatching {
    withContext(Dispatchers.Default) {
        if (!DownloadManager.isInitialized) null
        else drawerDownloadBadge(...)
    }
}.getOrNull()
```

第一版就是直接在 `produceState` 里读 `downloadImageList`，结果抽屉一打开就反复搬异常，
模拟器（5556）最后卡到连 `screencap` 都超时。这条写在这里，别人再加「抽屉里带数据的东西」时别再踩。

---

## 详情页读盘与「删完话卡片还写旧页数」（2026-12-07，`feat/picacg-download`）

质检报了两条，其实是两个不同的病，一个在详情页、一个在下载记录。

### 一、主线程读盘：`refreshChapterDownloads` 整段搬去 IO

原来每次刷新都是「逐话两次读盘」，而且全在 `viewModelScope`（主线程）上：

```kotlin
chapters.forEach { chapter ->
    val total = PicacgDownloads.chapterTotalPages(id, chapter.id)   // 内部先查库（DownloadDirs.warm）
    val downloaded = PicacgDownloads.localPageCount(id, chapter.id) // store(...) 也在外面
}
```

两个函数的 `store(galleryId)` 都在 `withContext(Dispatchers.IO)` **外面**，而 `store()` 要查库
（`DownloadDirs.warm` → `EhDB.getDownloadDirname`），这一下就落在主线程上。StrictMode 红字指的就是它。

现在换成一次读完：`PicacgDownloads.chapterPages(galleryId, chapterIds)`，整段 `withContext(IO)`，
**一次扫目录**，每话用 `ChapterStore.completePages(LocalChapter)` 这个新重载计数，不再反复扫。
`localPageCount` 与 `chapterTotalPages` 也各自把 `store()` 挪进 IO，其它调用点跟着受益。

### 二、删完话卡片还写 `24P`：写回那条路会**静默**失败

卡片上的「xP」读的是下载记录里的 `info.pages`（`DownloadCard` 的 `pagesNow`），
改它必须走 `DownloadManager` 的「改 `info.pages` → 写库 → `notifyFlow`」那条链路。
原来的收尾是：

```kotlin
PicacgChapterDeleteOutcome.RefreshPageTotal -> gidOf(galleryId)?.let { gid ->
    runCatching { DownloadManager.refreshPageTotal(SITE, gid) }.onFailure { AppLog.w(...) }
}
```

而 `refreshPageTotal` 自己还会经 `SourceDownloaders.pageTotalOf` 让源**再算一遍**页数，
算出来 ≤0 或者与记录相等就直接 `return@command`——**什么都不做、也不报错**。
外面又裹了一层 `runCatching`，于是「删了话、卡片没变」在界面上看起来像功能没做，日志里也没有失败。

现在的做法：

1. 判断抽成纯函数 `picacgPageTotalAction(剩几话, 盘上几页, 记录几页, 是否在下载)`，
   返回 `Keep / WriteBack / DropRecord / SkipRunning`，单测 `PicacgPageTotalActionTest` 锁住 7 条；
2. 新增 `DownloadManager.setPageTotal(site, gid, total)`：**调用方已经算出页数就直接写回**，
   不再让源算第二遍；`refreshPageTotal` 改成「算一次 → 转交 `setPageTotal`」，写入路径只剩一条；
3. `PicacgDownloads.syncPageTotal(galleryId)` 用磁盘实际页数校正记录，可重入：
   一致就什么都不做；盘上一话不剩就撤记录；任务在跑（`STATE_DOWNLOAD`/`STATE_WAIT`）就跳过，免得进度条分母跳；
4. 找下载记录**先按 `gidText` 精确匹配，再退回 `gid`**——`gidText` 是完整 24 位十六进制，
   `gid` 只是 60 bit 前缀，从列表/收藏/下载页不同入口拿到的 id 形态不完全一样，只按 gid 查会静默落空；
5. 详情页每次 `refreshChapterDownloads` 都顺手调一次 `syncPageTotal`，**打开详情页就能自愈**
   （删目录失败、进程被杀、外部存储被别的程序清掉，都能纠回来）。

日志（过滤 `PicacgDownloads`）：

```
I PicacgDownloads: deleteChapter 000000640000000000000000/2: left=1
I PicacgDownloads: syncPageTotal 000000640000000000000000 gid=26843545600 chapters=1 diskPages=12 dbPages=24 action=WriteBack
```

### 已知限制

- 页数按**清单里记的页数**算，不按「文件是否真的在」算：清单说 12 页、实际少了 3 张图，
  卡片仍写 12P（章节行会用 `completePages` 显示「已下载 9/12 页」，那里才是逐文件判断）。
- 这次没有设备可验（5556 的 qemu 卡在不可中断状态），两条修复只有单测与构建：
  `app 264 / core:common 233 / core:data 209`。设备复验由质检接手。

---

## 正文页图片的失败与过期处理（2026-12-08，`feat/picacg-download`）

真机上一定会遇到、假数据以前验不出来的两件事：**直链令牌过期**（401/403）和**一话十几张图同时打出去被限流**。
以前的表现分别是「一直转圈/裂图」和「集体慢慢失败，看起来像阅读器卡住」。

### 一、401/403 → 回详情刷新直链 → 只重放一次

picacg 的正文页地址带时效令牌，过期后取图回 401/403。现在：

```
取图 → 401/403 → 回详情重新取这一页直链 → 退避 300ms → 重放一次 → 还失败就报错
```

- 判据在 `PicacgImagePolicy.isTokenExpired(status)`：只认 401/403；500/404 换 URL 也没用，**不刷新**（省一次详情请求）；
- 刷新拿不到新直链就抛**原错误**，不掩盖；
- 重放只有一次，不会无限刷新；
- 落盘按**最终 URL**算扩展名（刷新后扩展名可能变）。

### 二、并发上限 3、连续失败 3 次就停

`PicacgPageLoader` 原来是「每页一个协程直接 launch，上限 12」——一话 12 张图同时打出去，
正好撞图床限流。现在：

- `Semaphore(3)` 管取图并发（`PicacgImagePolicy.MAX_CONCURRENT_FETCHES`），排队上限仍是 12；
- 成功一次把连续失败计数清零；连续失败 3 次 → `stopped = true`，不再自动发新请求，
  错误页文案变成「连续 3 次取图失败，已暂停自动重试」；
- 用户点「重试」（`force`）会清零计数并解除暂停；
- 错误页除了「重试」，还多了一个「回列表」——由 `LocalReaderExit`（CompositionLocal）注入，
  不用为它把回调穿过 GalleryPager 和三种 viewer。

重试退避：300 / 600 / 1200 / 2400ms 封顶。

### 三、怎么在设备上验（不用真账号）

账号页底部「内测假数据」里有 **「模拟直链过期」** 开关。打开后：

1. 第一次取 `/pages` 给 `token=stale`，地址变成 `https://fake.picacg.local/...`（走 HTTP 分支，不再是本地生成）；
2. 阅读器取图回 401 → 自动回详情刷新 → 第二次 `/pages` 给 `token=fresh` → 重放成功，图正常显示；
3. 日志（`adb logcat -s PicacgPageLoader`）能看到刷新与重放，成功后连续失败计数归零。

判据（质检可直接照做）：

```bash
adb logcat -s PicacgPageLoader PicacgHttp
# 打开开关 → 进任意哔咔本子读第 1 页 → 图正常出、没有「一直转圈」
# 关掉开关 → 行为与以前一致（本地假图，不经过 HTTP）
```

### 四、单测

- `PicacgImagePolicyTest` 9 条：401 刷新后重放成功（断言刷新一次、取图两次、退避过一次）、
  401 两次只重放一次就失败、403 同样算过期、500 不刷新、刷新拿不到就抛原错误、
  退避时长逐次翻倍且封顶、连续失败 3 次判定、并发 3 < 队列 12、状态码分类；
- `PicacgFakeTokenTest` 3 条（core）：开关关闭仍是本地假图、第一次旧令牌/第二次新令牌、
  每页地址都完整。

### 五、已知限制

- 真实 picacg 的 401 形态未验（没有账号）：代码按 HTTP 状态码判，假数据复现的是同一形态；
  若真实服务端把过期表达成 200 + 空 body，需要按实际响应补判据。
- 只对**阅读器的在线取图**做了刷新；下载队列（`PicacgDownloader`）里取页失败仍按原有重试逻辑走，
  没有单独做令牌刷新——下载有整本重试，暂不重复实现。
- 并发上限是每话 3；两话同时读（预取 + 当前）仍是各 3，没有全局总量限制。

---

## 下载队列里的直链过期刷新（2026-12-08，`feat/picacg-download`）

阅读器那条链路上一轮已经有「401/403 → 回详情刷新直链 → 重放一次」，**下载队列没有**：
一本 24 页要下几分钟，中间令牌过期几乎必然发生，原来的表现是整本重试（重拉全部页表），
代价大、而且新页表里的直链马上又会过期。

### 一、修法：只刷这一话，只重试这一页

- `DownloadTransfer` 不再抛 `IOException("HTTP 401")`，改抛 `DownloadHttpException(status, url)`；
  否则上层没法把「换直链能救」和「500 换什么都没用」分开，只能整本重试。
- `SourceDownloader` 加两个带默认实现的钩子（其它源不用动）：
  ```kotlin
  fun isExpiredLink(failure: Throwable): Boolean = false
  suspend fun refreshChapter(galleryId: String, chapterId: String?): List<DownloadPage>? = null
  ```
- `PicacgDownloader` 实现它们：判据**直接复用** `PicacgImagePolicy.isTokenExpired`（只认 401/403），
  不在下载器里再写一份——两边岔开就会出现「阅读器能自愈、下载不能」。
- runner 里一页失败后走 `retryExpiredPage(...)`：过期且这一话还没刷新过 → 重取**这一话**页表
  （一次详情，不是整本）→ 用新直链重试**一次**。同一话只刷新一次，后面几页直接用新直链。

### 二、整本重试的门槛

`shouldRefetchPlan(failedPages, attemptedPages)`：

| 情况 | 处置 |
|---|---|
| 1–2 页失败（本轮 12 页） | 只算这几页失败，任务收尾为失败；已下的留着下次续 |
| 连续 ≥3 页失败 | 整本重拉一次页表（gg.js 轮换、签名整体失效这类） |
| 一轮全挂（只有 1–2 页可下时） | 同上，整本重拉 |

页表本身取不到（`downloader.plan` 抛异常）仍然是任务失败，由用户重试——那是另一个量级的问题。

### 三、设备验法（内测假数据，不用真账号）

账号页 → 内测假数据 → 打开「模拟直链过期」→ 下载一本两话本：

1. 第一次 `/pages` 给 `token=stale`，第 1 话的直链取图回 401；
2. 下载第 1 话第一页时触发「刷新这一话」→ 第二次 `/pages` 给 `token=fresh`；
3. 之后 11 页直接用新直链，**不会再打详情**（日志里只有一次 `chapter 1 link expired, refreshed 12 pages`）；
4. 整个过程不出现整本重试：`adb logcat -s SourceDownload` 里没有 `refetch plan ...`。

```bash
adb logcat -s SourceDownload PicacgDownload
```

### 四、单测

- `PageRetryPolicyTest` 10 条：单页 401 刷新后重试成功、403 同样算、刷新失败则该页失败且不再撞一次、
  同一话只刷新一次、500/网络异常不刷新、刷新成功但重试仍失败、1–2 页失败不整本重拉、
  ≥3 页才整本重拉、一轮全挂也算；
- `PicacgDownloaderTest` +2：`isExpiredLink` 复用阅读器判据（401/403 true，500/IOException false）、
  `refreshChapter` 返回这一话 12 页、取不到时返回 null。

### 五、已知限制

- 刷新只覆盖「已经拿到页表、但直链过期」；**页表本身**拿不到还是要等整本/用户重试。
- 页数在刷新后变多/变少时只重算分母与清单，已下的页按页号继续对——页号语义变了（源改了排序）
  这种情况不在保护范围。
- 假数据的 `expiredToken` 是全局计数（第一次 `/pages` 旧令牌，之后新令牌），所以只有第一话会过期；
  这足够验「一页 401 → 刷新 → 重试」，但不能验「每话都过期」。

---

## 网络收藏的真实接口（2026-12-10 真账号实测）

### 一、原来的写法全 404

`users/favorites`（美式）在真接口上是**纯 404**（网关没这个路由），不是权限问题。同样 404 的还有
`favorites`、`user/favorites`、`users/self/favorites`、`comics/favorites`，分流 1/3 都一样。

根因：路径拼错了。PicaComic 最新源码（`lib/network/picacg_network/methods.dart`）用的是英式拼写：

```
getFavorites   → GET  users/favourite?s=dd&page=N
收藏开关        → POST comics/<id>/favourite
```

### 二、真账号实测结果

| 请求 | 结果 |
|---|---|
| `users/favourite?s=dd&page=1` | **200**，`data.comics.docs` 20 条，`pages=17`（≈340 本收藏） |
| `users/favourite?page=1&s=dd` | 200（参数顺序无所谓） |
| `users/favorites?page=1&s=dd` | 404 Not Found |
| `favourites?page=1` / `users/self/favourite` | 404 |
| `POST comics/<id>/favourite` | **200**，`data.action = "favourite"` 或 `"un_favourite"` |

最后一条是关键：**没有「加入/移出」两条路径**，只有一个开关，每次调用把当前状态取反。
所以 `PicacgApi.setFavorite(id, target)` 必须先读详情里的 `isFavourite`：

- 已经一致 → 不发请求（避免「界面显示已收藏、服务端却被切走」）；
- 不一致 → POST 一次切换。

### 三、代码改动

- `PicacgEndpoints.favorites()` → `users/favourite?...`；
- `PicacgEndpoints.favorite` / `unfavorite` 合并成 `favourite(id)`；
- `PicacgApi.setFavorite` 先读 `comic(id).isFavourite` 再决定是否 POST；
- 假数据（`PicacgFake`）同步改成单开关语义，回包带 `data.action`，失败（`failFavorite`）时**不改状态**；
- `PicacgFavoritesTest` 11 条（原来 7 条）：新增「已一致不发 POST」「两种方向都走同一路径」「英式路径」等。

### 四、实测工具

`tools/picacg-favorites-probe.py`（读 `D:/dev/credentials/hentaiworld-accounts.txt`，不打印密码/token）：

```bash
python tools/picacg-favorites-probe.py            # 探测候选路径
python tools/picacg-favorites-probe.py --toggle    # 验证开关（自动还原）
python tools/picacg-favorites-probe.py --chain     # 列表→详情→章节→页表→真下两张图
```

---

## 内测假数据下线（2026-12-10）

真账号链路验通之后，哔咔不再是「内测源」，假数据从用户可见面整体收掉。

### 一、用户看得见的变化

| 位置 | 之前 | 现在 |
| --- | --- | --- |
| 账号页标题 | `哔咔账号 · 内测` | `哔咔账号` |
| 账号页底部 | 「内测假数据 / 模拟未登录 / 模拟直链过期」三个开关（debug 包） | 整块删除，只剩分流 / 画质 / 排序 |
| 站点标签 | `最新（内测）`、`热门（内测）`、`分类（内测）`、`收藏（内测）` | `最新`、`热门`、`分类`、`收藏`（base 同步去掉 `(beta)`） |
| 列表页标题 | `最新 · 哔咔 · 内测` / `分类 · X · 内测` | `最新 · 哔咔` / `分类 · X · 哔咔` |
| 详情页标题 | `哔咔 · 内测` | `哔咔` |
| 未登录拦截页 | 底部多一行「当前是内测假数据」 | 只有「哔咔需要登录 / 去登录」 |

### 二、代码侧删了什么

- `Settings.picacgFake`（`picacg_fake` 偏好键）删除，老用户机器上这条键会在下次启动的自然清理里留在 DataStore，不再有人读。
- `PicacgRepository`：`fakeMode()` / `cachedFake` / `PicacgAccountState.fake` 全部去掉，`source()` / `signedIn()` / `accountEmail()` / `restoreIfNeeded()` 只剩真实路径。
- 删文件：`picacg/PicacgDownloadGlue.kt`（假图接下载链路的胶水）、`picacg/PicacgFakeImages.kt`（本地画 PNG）。
- `download/source/DownloadTransfer.kt`：去掉 `fakeImageProvider` 钩子（非 http(s) 地址的兜底），下载只走 OkHttp。
- `picacg/PicacgImages.kt`：去掉 `fake-image:` / 假图床分支与 `fakePathOf`，`fetchBytes` 直接 `PicacgHttp.bytes`。
- `PicacgShared.kt`：封面不再本地画图，一律 Coil。
- `EhApplication`：不再安装假图钩子。
- 列表 VM / 登录拦截页 / 详情页标题跟进去掉 `fake` 参数与角标。

### 三、`PicacgFake` 为什么没删

它是单测的假 HTTP，同时 iOS 的 `shared/` 冒烟路由（`DSH_SMOKE_ROUTE=picacg*`）直接引用它（`PicacgFakeHttp` / `PicacgFakeSession` / `numberOf` / `signedOut`）。
iOS 已停工但 CI 的 iOS 编译门禁还在跑，所以这次**没有把它挪进 `commonTest`**——挪了就得同时删那段 iOS 冒烟代码，那是果匠的范围。
现状：**App 生产代码零引用**，文件头已改成「测试夹具」。要彻底移出 commonMain，等 iOS 复工或码匠点头一起清。

### 四、验证

- `spotlessCheck` ✅；`core:common` / `core:data` / `app` 单测全绿；`assembleDebug` 与 `assembleRelease` 出得来。
- `aapt2 dump badging` 与 `strings.xml` 里搜不到「内测」「beta」。
- 假数据相关单测（`PicacgFakeTest` / `PicacgFakeTokenTest` / `PicacgFavoritesTest` / `PicacgDownloaderTest`）照旧全绿——去的是生产路径，不是夹具。
