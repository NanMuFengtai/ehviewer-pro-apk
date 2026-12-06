# 绅士漫画（htmanga / htcomic）调研计划

状态：**排队中，未开工**。排在 picacg 之后（码匠 2026-12-06 定的顺序）。
这份是计划 + 已知事实，不是完成版调研；动手前按 §4 逐条补齐，产出并进 `docs/PICACG.md` 同级的位置。

## 0. 先把名字理顺：它和「禁漫」不是一回事

| PicaComic 源 | 站点 | Pro 现状 |
| --- | --- | --- |
| `jm`（禁漫天堂） | 18comic.vip | **已实现**（`ui/screen/jm` + `JmApi`，AES 加密移动端接口） |
| `htmanga`（绅士漫画） | **www.wnacg.com** | **没做**，本文档的调研对象 |

依据：`lib/comic_source/built_in/ht_manga.dart`（`name: '绅士漫画'`、`key: 'htmanga'`）、
`lib/network/htmanga_network/htmanga_main_network.dart`（`baseUrl = appdata.settings[31]`）、
`lib/base.dart:63`（`"https://www.wnacg.com"`）。

所以「htcomic」这个说法如果指的是禁漫，那已经做完了；如果指的是绅士漫画，就是这一份。

## 1. 协议形态（从代码看的，未线上核对）

**HTML 抓取，不是 API。** 所有数据靠解析网页，和 hitomi/picacg 的 JSON 路线完全不同：

| 用途 | 地址形态 |
| --- | --- |
| 首页 / 分类块 | `{baseUrl}/`，`div.title_sort` 拿标题、`div.bodywrap > ul.cc > li` 拿本子 |
| 搜索 | `{baseUrl}/search/?q=<关键词>&f=_all&s=create_time_DESC&syn=yes`，翻页 `&p=N` |
| 列表翻页 | `albums-index-page-{N}-cid-{分类}.html` |
| 漫画页 | `{baseUrl}/photos-index-page-{N}-aid-{id}.html`（这一本，分页） |
| 某一话的页表 | `{baseUrl}/photos-gallery-aid-{id}.html`（图片列表） |
| 登录 | `{baseUrl}/users-check_login.html`（POST，Cookie 会话） |
| 收藏夹 | `/users-fav.html`、`/users-addfav.html` 这类表单接口 |

- 本子 id 从链接里的 `-aid-(\d+)` 抓。
- 列表项的信息在 `div.info`：标题、时间、页数（`info_col` 里逗号分隔，页数要抠数字）。
- 图片地址是 `//` 开头的协议相对 URL（`https:` + 它），域名可能不止一个。

## 2. 要确认的问题

1. **域名与可达性**：wnacg 有多个镜像/备用域名（PicaComic 允许用户改 baseUrl），国内可达性、是否需要代理、
   有没有 Cloudflare/验证码挡住列表页。
2. **是否必须登录**：列表/详情/阅读能不能游客看？收藏、评论才要登录？（PicaComic 有独立的登录态和 `loginFromAppdata`，
   说明会话会过期、需要重登。）
3. **HTML 结构稳定性**：选择器全靠 `div.bodywrap`、`ul.cc > li` 这些类名，改版就崩——这是这个源最大的维护成本。
4. **图片是否需要 Referer/UA/Cookie**：PicaComic 走普通图片库，但 wnacg 有防盗链，要实测。
5. **章节/话的语义**：绅士漫画一本通常「分页的图片流」而不是「多话」，是否需要 `chapters`？
   如果只有一本一组图，契约里 `chapters` 留空即可（和 hitomi 一样）。
6. **限流与礼貌抓取**：HTML 源没有 API 限流，更需要我们自己控制并发（首页一次几十个请求就已经很重）。

## 3. 对 Pro 的落点（初判）

- 走 core 的 `Source` 契约（`core/common/.../source/htmanga/`），和 hitomi/picacg 一致，
  这样 iOS 和换源重搜都能接。
- 解析用 `okio` + 正则/KMP 的 HTML 解析器（core 现在没有 jsoup；要么加一个多平台解析库，要么按现有 hitomi 的做法
  手写正则——**这个要和码匠定**，别自己引依赖）。
- `SourceCapability`：`LATEST` / `SEARCH` / `TAG_BROWSE`（分类）/ `RANDOM`（如果有）；收藏先不声明。
- 登录：app 侧 Cookie 会话（和 E 站同套），core 的 `SourceSession.cookieHeader()` 正好能用。

## 4. 动手前要做的（按顺序）

1. 用 curl 把首页 / 搜索 / 漫画页 / 图片各抓一次，落成夹具（脱敏），确认 200 且不是验证码页；
2. 确定 HTML 解析方案（手写正则 vs 引入库），跟码匠定；
3. 写 `docs/HTMANGA.md` 正式调研（对照 picacg 那份的六节）；
4. 再排实现，工作量估计不会比 picacg 小——**HTML 源的维护成本主要在解析改版**，不在请求。

## 5. 风险

- **改版即崩**：所有选择器都是站点私有类名，没有版本化接口。
- **域名轮换**：用户可改 baseUrl，说明官方域名不稳；要像 hitomi 一样把域名做成可覆盖设置。
- **反爬**：HTML 站点常见「403 + 验证码」，一旦触发不是重试能解决的，要能提示人工处理。
- **重**：列表页一次返回的卡片多、图片大，首屏要懒加载，别一次拉几十张原图。
