# hitomi 内容源：契约与落点（第一批）

状态：**已实测**（2026-12-05，本机 127.0.0.1:7890 代理）。本文是渔夫、果匠、质检的共同依据；实现偏离本文要先说。

## 0. 一句话

hitomi 已把静态资源域名从 `ltn.hitomi.la` 换成 **`ltn.gold-usergeneratedcontent.net`**，PicaComic 里那套硬编码域名已经失效；接口形状没变（nozomi 索引 + `galleries/{id}.js`），但**图片必须带 `Referer: https://hitomi.la/`，否则 404**。契约放 `core/common` 的新包 `com.ehviewer.core.source`，一套实现给 Android 和 iOS 共用。

## 1. 落点

| 层 | 位置 | 谁写 |
|---|---|---|
| 契约（接口/模型/错误/传输抽象） | `core/common/src/commonMain/kotlin/com/ehviewer/core/source/` | 码匠（已提交） |
| hitomi 实现 | 同目录下 `source/hitomi/`：`HitomiSource.kt`、`HitomiEndpoints.kt`、`HitomiApi.kt`、`HitomiIndex.kt`、`HitomiImages.kt`、`HitomiJson.kt` | 渔夫 |
| 单测 + 夹具 | `core/common/src/commonTest/kotlin/com/ehviewer/core/source/hitomi/`，夹具放 `core/common/src/commonTest/resources/hitomi/` | 渔夫 |
| Android 传输实现 | `app/src/main/kotlin/com/hippo/ehviewer/hitomi/HitomiHttp.kt`（Ktor OkHttp 引擎） | 渔夫 |
| Android UI | `app/src/main/kotlin/com/hippo/ehviewer/ui/screen/hitomi/`，照 nhentai 那套列表/详情/阅读器改 | 渔夫 |
| iOS 传输实现 + 差异清单 | `shared/src/iosMain/.../source/`（Ktor Darwin） | 果匠 |

为什么放 `core/common` 而不是 app：
1. iOS 的 `shared` 是另一套 UI，但可以共用 core；放 app 等于 iOS 再抄一遍。
2. core 不引 Ktor/OkHttp，只定义 `SourceHttp`，两端各用各的引擎，测试用 fake，不拉网络。
3. 不为这一个源新建 Gradle 模块，减少构建面。

契约文件（已存在，按它实现，不要改签名；要改先跟我说）：
- `SourceId.kt`、`SourceModels.kt`、`Source.kt`、`SourceHttp.kt`、`SourceSession.kt`、`SourceException.kt`

**章节（2026-12-06 契约变更，为 picacg 加）**：
- `SourceGalleryDetail.chapters: List<SourceChapter>`（`id` / `title` / `index` / `pageCount` 可空）；
- `Source.detail(id: String, chapter: String? = null)`。
- hitomi / nhentai / E 站没有「话」的概念：`chapters` 留空、`chapter` 参数忽略，`pages` 就是全部页；只传 id 的老调用行为不变。
- 有章节的源（picacg、禁漫）传 `chapter = SourceChapter.id` 取那一话的页，传 null 取默认话。

## 2. 模型映射（hitomi JSON → 契约）

`GET https://ltn.{domain}/galleries/{id}.js` 返回 `var galleryinfo = {...}`，**从第一个 `{` 开始截取**再按 JSON 解析。

| hitomi 字段 | 契约 | 说明 |
|---|---|---|
| `id`（数字） | `SourceGallery.id` | 转字符串 |
| `title` | `title` | |
| `artists[].artist` | `artists: List<String>` | 空数组/`null` 都归一成空列表，不要填 "N/A" |
| `groups[].group` | `groups` | |
| `parodys[].parody` | `parodies` | |
| `characters[].character` | `characters` | |
| `tags[].tag` + `tags[].url` | `SourceTag(namespace, name)` | namespace 从 url 前缀取（`/tag/` → `tag`，`/female/` 不存在，female/male 是 tag 的属性，见下） |
| `tags[].female` / `[].male` | 只影响显示后缀 `♀/♂` | 不进模型 |
| `language` | `language` | `english` / `chinese` / `japanese` / `korean` … |
| `type` | `kind` | `doujinshi` / `manga` / `artistcg` / `imageset` / `gamecg` / `anime` |
| `date` | `publishedAt` | 格式 `2026-12-05 02:13:00-06`（时区无冒号），按 `-06` 解析成 Instant |
| `files[]` | `pages` | 每项 → `SourceImage`，`width/height` 带上 |
| `files[].hasavif` | 忽略 | 实测 avif 404，统一用 webp |
| `video` 非空 | `hasVideo = true` | `files` 为 null，本批不做阅读 |
| `related[]` | `relatedIds` | 数字转字符串 |

列表卡片（`SourceGallery`）由同一份 `.js` 生成，不解析 HTML。25 条一页、并发 6 拉取；`.js` 单条 2–30 KB，imageset 可能 200 KB（1000+ 页），正常。

## 3. 端点（全部实测）

### 3.1 域名发现

```
GET https://hitomi.la/            → 200
页面里有 //ltn.gold-usergeneratedcontent.net/common.js
```

正则 `//ltn\.([a-z0-9.-]+)/` 取 `gold-usergeneratedcontent.net`，存为 `domain`，缓存 6 小时。域名会轮换（以前是 `hitomi.la`，现在 `gold-usergeneratedcontent.net`），**不要把域名写死**；发现失败时用设置项里的手填域名兜底。

所有 API/图片请求都要：
- `User-Agent`: 桌面 Chrome 或客户端自己的 UA（裸 `curl` 会 403）
- `Referer`: `https://hitomi.la/`（图片/缩略图**必须**，API 也建议带）

### 3.2 列表索引（nozomi）

| 入口 | URL |
|---|---|
| 最新 | `https://ltn.{domain}/n/index-{language}.nozomi` |
| 热门 | `https://ltn.{domain}/n/popular/{today\|week\|month\|year}-{language}.nozomi` |
| 标签 | `https://ltn.{domain}/n/tag/{tag}-{language}.nozomi` |
| 带命名空间标签 | `https://ltn.{domain}/n/tag/{namespace}:{name}-{language}.nozomi` |
| 标签+热门 | `https://ltn.{domain}/n/tag/popular/{period}/{namespace}:{name}-{language}.nozomi` |

`language` 取值：`all` / `chinese` / `english` / `japanese` / `korean` / `spanish` / `french` / `german` / `russian` / `italian` / `portuguese` / `thai` / `vietnamese` / `indonesian` / `hungarian` / `dutch` / `czech` / `polish` / `ukrainian` / `turkish` / `swedish` …（`index-*` 实测 `all/chinese/english/japanese` 都 200）。

**nozomi 格式**：大端 `int32` 数组，每 4 字节一个 gallery id。用 Range 读，别整包下：

```
GET /n/index-all.nozomi   Range: bytes=0-99
→ 206 Content-Type: application/x-nozomi
→ Content-Range: bytes 0-99/5013216      # 总字节数 / 4 = 总条数
```

分页：`page * 25` 起，取 25 个 id 对应的 100 字节窗口（按 4 对齐）；越界用 206 返回的实际长度判断 `hasMore`。
`index-all` 总量约 125 万本（5,013,216 字节），所以**不要一次拉全表**。

**坑**：标签 nozomi 文件不是每个 tag 都有。实测 `big breasts`、`full color`、`female:sole female` 有，`ahegao`、`stockings`、`school uniform` 直接 404（154 字节或 nginx 404）。所以：

- 首页/热门/已有标签快捷入口 → nozomi；
- **任意标签浏览和文本搜索 → 一律走 3.3 的 b-tree 索引**，不要指望拼 nozomi。

### 3.3 搜索索引（b-tree）

hitomi 的搜索是自定义 B 树，PicaComic 的实现可直接照抄逻辑（`D:\dev\PicaComic\lib\network\hitomi_network\search.dart`）。

```
GET /galleriesindex/version                     → 纯文本版本号，如 1796460584
GET /galleriesindex/galleries.{ver}.index       Range: bytes={addr}-{addr+463}
GET /galleriesindex/galleries.{ver}.data        Range: bytes={offset}-{offset+len-1}
```

- key = `sha256(term.lowercase().trim())` 前 4 字节
- 节点格式（大端）：
  ```
  int32 keysCount
  repeat keysCount: int32 keyLen + keyBytes
  int32 datasCount
  repeat datasCount: uint64 offset + int32 length
  uint64 subnodeAddress[17]        # 遇到 0 或比前一个小的就跳过
  ```
- 叶子判断：17 个子节点地址全 0
- `data` 段：`int32 count + int32 ids[count]`（大端）
- 每次 Range 读都要缓存（key = url + range），否则一次搜索几十个请求
- 命中后拿到的 id 列表就是该 tag/关键词的全部结果，再切片 + 拉 `.js` 水合

搜索词解析规则（照 PicaComic）：
- 空格分词，`-term` 是排除，`language:chinese` 是语言过滤
- `female:xxx` / `male:xxx` 走标签 nozomi（area=tag，tag 带上 `female:` 前缀）
- 不带冒号的普通词 → b-tree
- 多词：分别查 id 列表后取交集，再减掉排除项
- 分词逻辑在 core 共用层 `source/search/SearchTermParser`（Android/iOS 同一份），hitomi 只做语言码校验
- `language:` 的值必须在 `HitomiEndpoints.LANGUAGES` 里；像语言码但站点没有的（`language:chine`）直接报
  `Unsupported(LANGUAGE_FILTER, "hitomi 不支持的语言代码「chine」")`，**不要**拼 `index-chine.nozomi` 去撞 404

**验收要求**：至少用 fixture 把节点解码 + 二分查找跑通，再对线上 `big breasts`、`sole female` 各验一次。

### 3.4 详情

```
GET https://ltn.{domain}/galleries/{4380650}.js   → 200, 3063 bytes, text/javascript
```

`var galleryinfo = {"title":...,"files":[...],"tags":[...],"related":[...]}`。
注意 `files` 里 `haswebp` 字段可能没有（现在只有 `hasavif`），**不要拿 `haswebp` 判断**，统一请求 `.webp`。

### 3.5 图片

先取 `gg.js`（带 `Referer: https://hitomi.la/reader/{id}.html`）：

```
GET https://ltn.{domain}/gg.js    → 22 KB

var o = 1;                       # 初始 o
switch (g) { case 1523: ... case 4082: ... o = 0; break; }
b: '1796457601/'                 # 路径前缀
```

计算（`hash` 是 `files[i].hash`，64 位十六进制）：

```kotlin
val last3 = hash.takeLast(3)                       // 例 "fa7"
val g = (last3[2] + last3.substring(0, 2)).toInt(16)   // "7fa" = 2042
val bit = if (g in cases) 1 - o else o             // 0 → w1, 1 → w2
val dir = "${last3[2]}/${last3.substring(0, 2)}"   // "7/fa"
```

| 资源 | URL |
|---|---|
| 正文页 | `https://w{1\|2}.{domain}/{b}{g}/{hash}.webp` |
| 封面/缩略图 | `https://tn.{domain}/webpbigtn/{dir}/{hash}.webp` |

实测（gallery 4380650，hash `34c5…e6fa7`）：
- `https://w1.gold-usergeneratedcontent.net/1796457601/2042/34c5….webp` → **200, 224,488 B, image/webp**
- `https://tn.gold-usergeneratedcontent.net/webpbigtn/7/fa/34c5….webp` → **200, 52,702 B**
- 同一 URL **不带 Referer → 404**；带 `Referer: https://hitomi.la/reader/{id}.html` 也 200
- `.avif` → 404（`hasavif:1` 也别用）

`gg.js` 缓存 10 分钟；图片 404 时**刷新一次 gg.js 再重试一次**（域名映射会变），仍 404 才算失败。
`SourceImage.headers` 必须带 `Referer: https://hitomi.la/`（读者、下载器、Coil 都要透传，不能只传 URL）。

视频画廊：`files == null`、`video != null`，本批 `hasVideo=true`，详情只展示封面 + 「暂不支持播放」。

## 4. 错误、重试、限流

| 情况 | 映射 | 处理 |
|---|---|---|
| 连接失败/超时/TLS | `SourceException.Network` | 2 次重试（500ms、1500ms） |
| 403 / 503 | `SourceException.Http(status, url)` | 不重试；提示"可能被 Cloudflare 拦，检查代理/VPN" |
| 404（详情） | `SourceException.NotFound` | 不重试 |
| 429 | `SourceException.RateLimited(retryAfter)` | 等 `Retry-After`，没有就 3s |
| JSON/索引格式错 | `SourceException.Parse` | 不重试，带 200 字上下文日志 |
| 标签不存在/空结果 | 正常返回空页 | 不是异常 |

并发：元数据 6、图片 4、索引 4；全局令牌桶 8 req/s（沿用 nhentai 那套实现）。
单请求超时：连接 8s，读 15s；callTimeout 45s（整份 index 在慢链路 + 代理下会到 30s 以上）。

**单条命名空间查询必须按页 Range 读**：`female:sole female` 的 tag nozomi 整份 **1.9MB**，
`language:chinese` 的 index 约 **800KB**；整包下载在模拟器 + 代理下会顶到 callTimeout（质检实测 Timeout）。
`HitomiSource.pagedSearch` 对「单个 `ns:value` / 单个 `language:xx` / 裸词的 female·male 回退」
直接 `Range: bytes=page*25*4-(page*25*4+99)` 读一页（100 字节），总量从 `Content-Range` 拿。
多词、排除、交集仍走完整 `HitomiIndex.search`。

## 5. 缓存

| 数据 | 位置 | TTL |
|---|---|---|
| `galleries/{id}.js` | 内存 LRU 500 条 | 24h |
| `gg.js` | 内存（按 domain） | 10min |
| `galleriesindex/version` | 内存 | 1h |
| 索引 Range 读 | 内存 LRU 256 条 | 进程生命周期 |
| nozomi id 列表（前 5 页） | 内存 | 10min |

写盘缓存放 `cacheDir/hitomi/` 可以后加，本轮先内存。

## 6. 验收（渔夫交付时必须逐条给证据）

**单测（离线，核心）**
1. `gallery.js` 夹具：18 页、artists 空、tags 2 组、related 5 个 → 字段全对
2. `gallery.js` 夹具（1000+ 页 imageset）：`pageCount`、`pages.size` 正确
3. `gg.js` 夹具：`o=1`、`b` 解析、2042 在 cases 里 → `w1`；不在 cases → `w2`；`dir` 顺序正确
4. nozomi 40 字节 → 10 个 id；`Content-Range` 总量解析
5. b-tree 节点夹具：keys/data/subnode 解码 + 命中/未命中
6. 错误映射：404 → NotFound、403 → Http、坏 JSON → Parse
7. 超时重试：fake http 前两次抛异常，第三次成功

**联调（模拟器 + 代理，必须跑）**
1. 最新页 0 出 25 张卡（封面能显示）
2. 热门/今天、热门/周
3. 详情 4380650：18 页、标题、artist、tags
4. 阅读器第 1 页显示原图，滑动到第 2 页
5. 搜索 `big breasts` 有结果；点标签 `female:sole female` 有结果
6. 断网 → 出错误页 + 重试可用

**构建**：`:app:assembleDebug` 通过，APK 能装能进。

## 7. 已知限制（写进交付说明，不要藏）

1. **国内必须挂代理/VPN**：hitomi.la 与 gold 域名本机直连 TLS 失败，走 7890 代理才通。App 内没有代理设置，靠系统 VPN。
2. 域名会轮换（gold → 下一次未知）：已做发现 + 手填兜底，但每次轮换可能要先更新一次。
3. 视频画廊（animate）不读，只标出来。
4. 标签 nozomi 不完整，所以标签浏览统一走索引；索引格式变了要跟着改。
5. 本批不做收藏/登录（hitomi 无账号体系）。

## 8. 实测记录（可复现）

```bash
curl -x http://127.0.0.1:7890 -k -A '<Chrome UA>' -e 'https://hitomi.la/' \
  -r 0-99 https://ltn.gold-usergeneratedcontent.net/n/index-all.nozomi -D -
# 206, Content-Range: bytes 0-99/5013216

curl -x http://127.0.0.1:7890 -k -A '<Chrome UA>' -e 'https://hitomi.la/' \
  https://ltn.gold-usergeneratedcontent.net/galleries/4380650.js
# 200, 3063 bytes, var galleryinfo = {...}

curl -x http://127.0.0.1:7890 -k -A '<Chrome UA>' -e 'https://hitomi.la/' \
  https://ltn.gold-usergeneratedcontent.net/gg.js
# 200, 22859 bytes, b: '1796457601/'
```

图片正反例：
```bash
# 200
curl -e 'https://hitomi.la/' ... https://w1.gold-usergeneratedcontent.net/1796457601/2042/34c5….webp
# 404（去掉 -e）
```
