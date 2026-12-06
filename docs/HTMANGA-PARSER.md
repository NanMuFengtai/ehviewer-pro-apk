# 绅士漫画（htmanga / wnacg）解析方案

状态：**原型已跑通，等码匠点头再写完整 Source + UI**。
分支 `feat/htmanga`，原型在 `core/common/.../source/htmanga/`（`Html.kt` + `HtmangaParser.kt` + 模型），夹具单测 12 条。
实测日期 2026-12-06，样本全部走本机 `127.0.0.1:7890` 代理直连 `www.wnacg.com`。

## 1. 结论

**推荐：在 core/commonMain 里手写一个极简 HTML 解析器**（约 260 行，本次原型就是），不引第三方库、不做 Android-only。

理由三条：

1. **需要的东西很少**：列表/详情/阅读页一共只用 `li.gallary_item`、`div.info_col`、`div.userwrap h2`、`label`、`a.tagshow`、`div.pic_box.tb`、`div.paginator` 这几类“标签 + class”选择器，没有一个需要 CSS 组合、伪类或 DOM 操作。
2. **iOS 必须能用**：`Source` 契约在 `core/common`，解析放 commonMain 才能让 iOS 直接复用、换源重搜也才一致；Android-only 会把这两条都堵死，后补等于重写。
3. **站点的 HTML 是 jQuery 时代手写的**：结构规整、标签闭合，反而不需要浏览器级纠错。原型里对坏标记的策略是“少解析、不抛异常”，夹具里专门有验证码页/半截 HTML 两条用例。

不推荐另外两条：KMP 版的 ksoup 是 0.2.x、体积和 iOS 链接风险都要重新评估；Android 用 jsoup 会让 iOS 再写一遍解析，维护两份选择器。

## 2. 候选对比

| 方案 | 优点 | 问题 | 结论 |
| --- | --- | --- | --- |
| 手写极简解析器（commonMain） | 零依赖、iOS 直接用、行为完全可控、单测好写 | 只支持 tag/class/attr，不支持的复杂选择器要现加 | **推荐**，原型已验证 |
| ksoup（KMP 版 jsoup） | API 与 jsoup 一致、选择器全 | 0.2.x、额外依赖 + iOS 链接体积、引擎包（korlibs）不确定 | 备用：如果以后页面变复杂再评估 |
| Android-only jsoup（app 模块） | 成熟 | 碰不到 core 的 `Source`，iOS 必须重写；换源重搜也接不上 | 否 |

## 3. 实抓事实（2026-12-06）

| 项 | 结论 |
| --- | --- |
| 域名 | `www.wnacg.com` 直连 200；站点页脚还列了 `wnacg.ru`、`wnacglink.com`（域名要做成可覆盖设置，和 hitomi 一样） |
| 编码 | 响应头 `charset=UTF-8`，正文 UTF-8，无乱码 |
| 游客可读 | 首页 / 搜索 / 详情 / 阅读页**不登录全部 200**；登录只影响收藏、评论、书架 |
| 反爬 | 本次抓 6 个页面没遇到验证码；但站点有 `slider-captcha.js`，触发后表现为「請輸入驗證碼」页（无 `gallary_item`），要能识别并提示人工处理 |
| 图片防盗链 | **没有**。同一张图带不带 `Referer` 都是 `200 image/webp`，大小一致（1,923,106 B） |
| 图片地址 | 协议相对 `//img5.qy0.ru/data/4100/84/001.webp?verify=1796515200-<40位签名>`；**带签名**，同图两次请求签名相同，时间戳是当天 00:00 UTC → 至少按天有效，但不要长期缓存 URL |
| 详情页顺带 | 已经有「看過這本的人也看了／相似標籤推薦」模块（`div.ar_wrap`、`.ar_grid`、`.ar_item`），以后做 htmanga 的相关推荐可以直接吃这个，不用自己算同标签 |

## 4. 页面结构与选择器

### 4.1 列表页（含搜索、分类）

```
/albums-index-page-{N}.html              全站最新第 N 页
/albums-index-cate-{C}.html              分类第 1 页
/albums-index-page-{N}-cate-{C}.html     分类第 N 页
/search/?q=<kw>&f=_all&s=create_time_DESC&syn=yes   搜索第 1 页
/search/index.php?q=<kw>&m=&syn=yes&f=_all&s=create_time_DESC&p={N}  搜索第 N 页
```

> 注意：分类参数是 **`cate`** 不是 `cid`。实测 `/albums-index-page-2-cid-1.html` 虽然 200，但返回的是全站最新（`cid` 被忽略），照 PicaComic 的 `cid` 写会静默拿错列表。

| 字段 | 选择器 |
| --- | --- |
| 卡片 | `div.gallary_wrap ul.cc > li.gallary_item` |
| 链接/ID | `div.pic_box > a[href]` → `/photos-index-aid-(\d+).html` |
| 标题 | `div.info > div.title > a` 的 `title` 属性（或文本），可能带 `<em>` 高亮标签，要剥掉 |
| 封面 | `div.pic_box img[src]`（协议相对） |
| 页数 / 时间 | `div.info > div.info_col`，文本形如 `62張圖片，\n創建於2026-12-06`（全角逗号） |
| 当前页 | `div.paginator span.thispage` |
| 总页数 | `div.paginator a` 里的最大数字 |

### 4.2 详情页（第 1 页缩略图）

```
/photos-index-page-{N}-aid-{id}.html    详情 + 第 N 页缩略图（每页 12 张）
/photos-gallery-aid-{id}.html           阅读页（整本图片表）
/photos-slide-aid-{id}.html             「下拉閱讀」无限滚动页
```

| 字段 | 选择器 |
| --- | --- |
| 标题 | `div#bodywrap.userwrap > h2` |
| 封面 | `div.asTBcell.uwthumb > img[src]`（**四个斜杠** `////t4.qy0.ru/...`，要归一化） |
| 分类 | `div.asTBcell.uwconn > label` 第一项 `分類：同人誌／漢化` |
| 页数 | 同上的 `頁數：62P` |
| 编号 | 同上 `編號：wnacg410084` → 数字部分 |
| 标签 | `a.tagshow`，链接是 `/albums-index-tag-<urlencoded>.html` |
| 上传者 | `div.asTBcell.uwuinfo > a > p` |
| 简介 | `div.asTBcell.uwconn > p`（直接子节点） |
| 缩略图 | `div.pic_box.tb > a > img[src]` |
| 缩略图分页 | `div.paginator span.thispage` / `a` 最大数字 |

### 4.3 阅读页（图片表）

图片写在 JS 数组里（引号被转义），按出现顺序就是页序：

```
document.writeln("  var imglist = [{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/001.webp?verify=...\", caption: \"[001]\"}, ...")
```

原型用一条正则抓 `//<host>/data/<id>/<id>/<page>.<ext>?verify=...`，去重保序后补 `https:`。
只认 `/data/<数字>/<数字>/` 这种路径，不会把站点的 `/themes/...` 静态图混进来。

## 5. 原型（已提交在本分支）

```
core/common/src/commonMain/kotlin/com/ehviewer/core/source/htmanga/
  Html.kt            极简解析器：标签/属性/实体/注释/script 原样文本 + 按 tag/class 查节点
  HtmangaModels.kt   HtmangaComic / HtmangaListPage / HtmangaDetail / HtmangaGallery
  HtmangaParser.kt   parseList / parseDetail / parseGalleryImages / resolveUrl
core/common/src/commonTest/kotlin/com/ehviewer/core/source/htmanga/
  HtmangaFixtures.kt 夹取自实抓页面（节选真实标记）
  HtmangaParserTest.kt 12 条
```

夹具单测覆盖：列表字段（id/标题/页数/时间/封面补全）、分页（当前页 2 / 总页 15396）、空列表页、验证码页、
详情字段（标题/封面四个斜杠/分类/页数/标签/上传者）、缩略图与分页、坏 HTML 不抛异常、
阅读页 8 张带签名图片且顺序正确、无图页返回空、URL 归一化（`////`、`//`、`/path`、绝对）、实体解码、未闭合标签。

```
:core:common:testAndroidHostTest --tests "*HtmangaParserTest"    tests=12 failures=0
```

## 6. 完整实现的落点（待批）

- `HtmangaSource : Source`，`SourceId.HTMANGA`（需要新增枚举值，属于契约改动，单独 commit）。
- `capabilities`：`LATEST` / `SEARCH` / `TAG_BROWSE`（分类）；`RANDOM` 暂时没有稳定入口，不声明。
- 章节：站点是「一本 = 一组图」，没有多话概念，`chapters` 留空、`detail()` 的 `chapter` 参数忽略（和 hitomi 一致）。
- 登录：只影响收藏，先不做账号体系；Cookie 会话可以用现有的 `SourceSession`。
- 翻页/搜索的 URL 拼装放进 `HtmangaEndpoints`，域名走可覆盖设置（默认 `www.wnacg.com`）。
- 图片 URL 带 `verify` 签名且**按天有效**，阅读页每次进都要重解析；不能把图片 URL 长期落库。

## 7. 风险

1. **改版即崩**：全部靠私有 class 名，没有版本化接口。缓解：选择器集中在一个文件、夹具单测覆盖每个字段，改版时改一处 + 改夹具。
2. **域名轮换**：默认域名 + 用户可改，和 hitomi 的处理一致。
3. **验证码**：识别到「驗證碼」且无卡片时抛 `SourceException` 的可读错误，不要无限重试。
4. **签名过期**：图片 URL 过期会 403，阅读页重进重新解析即可；不要把整本图片 URL 持久化。
5. **请求量**：列表一页 20 张卡 + 封面；要实现懒加载，别一口气拉原图。

## 8. 顺带发现

详情页自带「看過這本的人也看了」模块（`div.ar_wrap`，样式是 2026-10-21 加的），里面是同类作品卡片。
以后 htmanga 做「相关推荐」直接解析这个块即可，不需要像 E 站那样自己搜同作者。
