# iOS 本地收藏

状态：**已做**（2026-12-06，分支 `feat/ios-favorites`，基于 main `30c460b`；
编辑/删除在 `feat/ios-favorites-edit`，基于 `5ddf5ad`）。
对齐 Android 25 版起的「两条轴」：**本地收藏**独立于**网络收藏夹**，可以同时存在；
hitomi / 绅士漫画 / 禁漫只有本地那一条轴。

---

## 1. 摸清之前的现状

| 源 | 详情页收藏按钮 | 实际行为 |
|---|---|---|
| E 站 | 「收藏」 | 走 `EhSource.addFavorite`（网络默认夹），本地没有任何记录 |
| nhentai | 「收藏」 | 走 `NhentaiApi.setFavorite`，同样只有网络 |
| hitomi | 「收藏」 | `return false` → 显示「收藏失败，先登录」——**这个站根本没有账号体系** |
| 绅士漫画 | 「收藏」 | 同上，永远「失败」 |
| 禁漫 | 「收藏」 | 走 `JmSource.setFavorite`（网络），和 Android 的「禁漫只切本地」不一致 |

另外：**没有本地收藏页**，抽屉里 hitomi/绅漫连「收藏」入口都没有（因为没东西可展示）。
已收藏状态也不从任何地方读回来——退出重进按钮还是「收藏」。

---

## 2. 存储：`store/LocalFavoritesStore.kt`（Prefs）

```
item key   local_fav.<SITE>.<gid>  →  这个条目的 JSON（标题/封面/封面头/token/时间）
index key  local_fav.index         →  ["HITOMI|4380650", ...]
```

- **存在与否看 item key**，一次 get 就知道「是否已收藏」，不用扫表。
- 索引只是为了能列出来（Prefs 没有枚举 key 的能力）。索引是**缓存**：
  `all()` 读的时候发现某条的 item key 没了就顺手剔掉，不会出现幽灵条目。
- **封面要带头**：hitomi 的缩略图不带 `Referer: https://hitomi.la/` 会 404，
  所以条目里连 `SourceImage.headers` 一起存，收藏页渲染时透传给 `CoverImage`。
- **与 Android 不互通**：Android 的在 Room 里、会跟着 WebDAV 同步；iOS 这份只在本机。
  等 core 数据层跨端（或下载功能需要共用落盘索引）后再统一。

---

## 3. 详情页

| 站点 | 点「收藏」 | 菜单内容 |
|---|---|---|
| hitomi / 绅士漫画 | 直接切换本地 | 无（没有账号，弹菜单只是噪音） |
| 禁漫 | 直接切换本地 | 无（和 Android 一致：`supportsNetworkFavorites` 只有 E/N） |
| E 站 / nhentai | 弹 `FavoriteMenu` | 「本地收藏」（两条轴互不影响）／「网络收藏」；未登录时网络项禁用并写明「网络收藏夹需要登录，当前只切换本地收藏」 |

按钮文案：`localFav || 网络已收藏` → 「已收藏」。

---

## 4. 本地收藏页

抽屉新增「本地收藏」（五个站点都有，图标是空心心），打开 `LocalFavoritesScreen`：

- **按站点隔离**（`LocalFavoritesStore.all(site)`），和 Android 的 `LOCAL_FAVORITES` 按站点查询一致
- 两列网格：封面 + 两行标题，点进同站详情
- 空态写明「本地收藏只存在这台设备上，不同步」
- 原来的「收藏」（网络）入口保持不动，E/N/禁 还是各站自己的网络列表

### 4.1 删除与编辑（`feat/ios-favorites-edit` 补）

- 右上角「编辑」→ 每张卡右上角出现红色 ✕ → 点 ✕ 弹「删除这条收藏？」→ 删完列表立刻少一条；
  删到空自动退出编辑态并显示空态文案
- 「清空」只清**当前站点**，同样先弹确认框
- 为什么不用侧滑：两列网格里 `SwipeToDismissBox` 会和竖向滚动抢手势（Android 这轮刚踩了
  横向滚动容器吞 tap 的坑，这边不想再赌一次）。选「编辑 + ✕」是有意的。
- 删除共用 `LocalFavoritesStore.remove`，和详情页取消收藏是同一条路径，两边状态不会分叉

### 4.2 返回父页面

从收藏页/历史页点进详情时记 `detailParent`，详情返回回那一页（不是回主列表）。
不是礼节问题：**从收藏页进详情取消收藏，返回必须回收藏页才看得到「少了一条」**。
相关推荐点进去的详情，返回回原来那本的详情。

### 4.3 Android 那个横向滚动坑，iOS 没有

Android 的收藏/相似/压缩包/种子四个按钮原来在 `horizontalScroll` 的 Row 里，横向滚动容器
会吞掉 tap（质检实测：点没反应、短滑跳到另一本书）。iOS 这边查了一遍：

- 详情页两个页面（`SourceDetailScreen` / `DetailScreen`）的按钮排都是**普通 Row**，没有 `horizontalScroll`
- 全工程只有两处横向容器：分类 chips（`SourceListScreen` 的 `LazyRow`）和相关推荐（`RelatedRow` 的 `LazyRow`），
  `LazyRow` 的子项点击是它自带的正常路径，不会吞 tap
- 所以**不需要改**，这条只作记录

**后续（Android 侧）**：质检后来发现根因不在横滚容器——是 Material3 1.9 的
`FilledIconButton(shapes = ...)` / `FilledTonalIconToggleButton(shapes = ...)` 在 180320 上
点不动（同页普通 `FilledTonalButton` 正常），码匠已把 Android 那排换成标准 `IconButton` +
背景色。iOS 这边用的是标准 `Button` / `OutlinedButton` / `TextButton`，**不受影响，无需改动**。

---

## 5. 冒烟

`ios-hitomi-smoke.yml` 新增两条（hitomi 不需要登录，runner 上能真跑）：

| 路由 | 做什么 | 看什么 |
|---|---|---|
| `hitomi-fav` | 给 4380650 写一条本地收藏 → 进详情并滚到底 | 按钮是「已收藏」 |
| `local-favs` | 同样写一条 → 打开本地收藏页 | 网格里列出这一本、封面出图 |
| `hitomi-unfav` | 删掉这条收藏 → 进详情并滚到底 | 按钮回到「收藏」 |
| `local-favs-empty` | 删掉这条收藏 → 打开本地收藏页 | 「还没有本地收藏」空态 |

四条在**同一个模拟器安装**里按顺序跑：先写、再列、再删、再看空态，
所以证明的是「落盘 → 跨进程仍在 → 删除后两边状态一致」（Prefs 跨进程，收藏页与详情读同一个 store）。

**实拍**（`run 47638900212` SUCCESS，产物 `out/favedit/`）：

- `hitomi-fav.png`：详情底部「**已收藏**」
- `local-favs.png`：标题「**本地收藏（1）**」，右上「编辑 / 清空」，网格里这一本封面出图
  （封面出来说明条目里存的 `Referer` 头生效了）
- `hitomi-unfav.png`：删掉后再进详情，按钮回到「**收藏**」，封面/标签/「續讀 6」都在
- `local-favs-empty.png`：「本地收藏（0）」+「还没有本地收藏」空态文案
- `crash.log` 无异常。`hitomi-unfav` 那条 `PROCESS_GONE_AFTER` 是 workflow 里
  `launchctl list | grep` 的老假阳性（截图完整、下一轮照常启动，之前几批也遇到过）

**实拍**（`run 47631425220` SUCCESS，产物 `out/fav/`）：

- `hitomi-fav.png`：4380650 详情底部「**已收藏**」+「續讀 6（共 18 页）」（同一安装里前一条路由留下了进度）
- `local-favs.png`：本地收藏页标题「**本地收藏（1）**」，网格里这一本封面出图、标题两行截断
  —— 封面能出来就说明条目里存的 `Referer` 头生效了（不带头 hitomi 缩略图会 404）
- 两条路由 `PROCESS_ALIVE_AFTER`，`crash.log` 无异常

---

## 6. 双端差异

| 项 | Android | iOS |
|---|---|---|
| 存储 | Room `LOCAL_FAVORITES`（`(SITE,GID)`，外键到 GALLERIES） | Prefs `local_fav.<SITE>.<gid>` + 索引 |
| 同步 | 跟 WebDAV 走 | 只在本机 |
| 本地收藏列表 | FavoritesScreen 里和网络分栏 | 独立「本地收藏」页，按站点隔离 |
| 网络夹 | 菜单里 10 个夹（0–9）+ 备注 | 只有一个「默认夹」开关 |
| E 站网络收藏移出 | 支持 | **不支持**（`EhSource` 只有 `addFavorite`，没有 favcat/移除接口） |
| 已读网络收藏状态 | 详情接口带 `favoriteSlot` | **读不到**，所以菜单里网络项总是「加入」 |
| 禁漫 | 只有本地 | 同（这轮把 iOS 原来的网络收藏改成本地，和 Android 对齐） |

---

## 7. 只能手测的

1. E 站/nhentai **登录后**的菜单：本地与网络两个动作互不影响（runner 上没有账号）。
2. 切站点后打开「本地收藏」，确认只看到当前站点的条目。
3. 收藏页「编辑」→ ✕ → 确认删除：列表少一条、返回后详情按钮回「收藏」（冒烟只验了删除后的两个状态，
   没验点击流程——冒烟没有输入能力）。
4. hitomi 收藏页封面是否出图（这条冒烟能看，但只覆盖一本）。
5. 禁漫详情点收藏 → 不弹菜单、直接切本地。
6. 「清空」确认框：只清当前站点，切到别的站点还在。

## 8. 已知限制

1. **网络收藏夹只做了默认夹那一个动作**：E 站 10 个夹子要 `EhSource` 加 `favcat` 参数和移出接口，
   nhentai 的收藏夹本来就只有一个，所以两者行为不同（`networkRemovable`）。
2. **不读网络收藏状态**：E/nhentai 已收藏的书，菜单里仍显示「加入网络收藏」，
   点了会在站点侧重复加一次（E 站是幂等的，nhentai 会翻转）。要修得解析详情页的收藏浮层
   或用 `/api/v2/galleries/{id}` 的 `favorites` 字段，留给下一批。
3. **收藏页不是响应式的**：进详情取消收藏后返回，页面会重建所以看到的是新数据；
   但页面在自己可见时不会监听 store 变化（没有共享的 Flow）。
4. **收藏页没有排序 / 搜索 / 多选导出**，清空只能整站清。
5. **删除只能一条一条点**，没有多选批量删（等下载/导出那批的多选栏一起做）。

---

## 6. 网络收藏夹补齐（2026-12-07，`feat/picacg-download`）

原来 E 站只有「加入默认夹」一个动作：没有 favcat 参数、不能移出、没有 10 个夹。
这一轮把网络那一条轴补全，**本地收藏那段一行没动**。

### 6.1 线上格式放在 core

`core/common/.../source/eh/EhFavoritesApi.kt`，三个请求的字段拼法单拎成 `EhFavWire` 纯函数：

| 动作 | 请求 | 关键字段 |
|---|---|---|
| 加入 / 换夹 | `POST gallerypopups.php?gid&t&act=addfav` | `favcat=<0..9>&favnote=…&apply=Apply+Changes&update=1` |
| 移出 | `POST gallerypopups.php?gid&t&act=deletefav` | 空表单（不能再带 favcat，否则被当成「移到某个夹」） |
| 批量移动/移出 | `POST favorites.php?favcat=<源夹>` | `ddact=favN` / `ddact=delete` + `modifygids[]=…` |
| 查当前夹 | `GET gallerypopups.php?gid&t&act=addfav` | 解析 `<option value="3" selected>` |

为什么要抽出来测：**字段写错不会报错**，服务端照样回一页「操作成功」，
用户以为收藏了其实没有，真机也很难看出差别。`EhFavoritesApiTest` 14 条直接对着 URL / 表单体断言。

两条容易踩的：

- 单本是裸数字 `favcat=3`，批量是带前缀的 `ddact=fav3`，两边不一致是站点行为，不是笔误；
- 未登录也是 HTTP 200，只能认正文里的 `You are not signed in` / `请先登录`，所以 core 里把它映射成 `Unauthorized`。

批量加入**必须逐本、间隔 1 秒**（原版 issue #1190 就是并发打出来的重复项）。
`addAll` 的 `sleep` 是构造参数，单测注入 0 免得等 3 秒；中途失败直接抛，已加的几本不回滚。

### 6.2 iOS 接线

`EhSource` 把 ktor 客户端包成 core 要的 `SourceHttp`（复用同一个客户端，cookie 由 `EhSource` 自己带）：

```kotlin
private val favorites by lazy { EhFavoritesApi(http = ktorAdapter, origin = host) }
suspend fun favoriteSlot(gid, token): Int?          // 菜单里标当前夹
suspend fun modifyFavorite(gid, token, dstCat, note) // 0..9 加入/换夹
suspend fun removeFavorite(gid, token)               // dstCat = -1
suspend fun addFavorites(items, dstCat): Int         // 批量加入，1 秒间隔
```

`addFavorite(gid, token)` 保留成 `modifyFavorite(.., 0)`，只留给老调用点。

### 6.3 菜单

`FavoriteMenu` 从「一个网络开关」变成：

- 网络已登录 + 有 10 个夹 → 列出 `Favorites 0..9`，当前夹打 ✓，已收藏时多一行「移出网络收藏」；
- 未登录 → 网络项禁用 + 一句「网络收藏夹需要登录，当前只切换本地收藏」；
- nhentai（`categories` 为空）→ 退回单行开关，行为不变。

当前夹在**打开菜单时**才查一次（`GET gallerypopups.php`），不是每次进详情都查；
查失败就当没收藏，只影响有没有 ✓，不影响加入/换夹。

### 6.4 已知限制

- **夹名固定是 `Favorites 0..9`**：用户改过的名字在收藏夹页面上，要再解析一页 HTML 才有，这一版没拉；
- **真机没验**：没有 E 站账号，三种请求的形状靠单测钉住；账号到位要验「加入夹 3 → 移出 → 换夹」；
- **收藏夹容量前置判断没做**（10 个夹 × 容量上限），满的时候表现为服务端报错；
- 批量移动的**返回列表没解析**（Android 那边 `FavoritesParser` 会回填被移动的条目）；
  iOS 目前是操作成功后让 UI 自己刷新，够用但不省一次请求。

### 6.5 iOS 侧验证（假传输，run 47723923509）

渔夫本地编不了 `shared`（没有 jvm target），所以这三处只有 CI 能验：`7f6b565` + 本分支
framework 编译通过。另加一条 `eh-fav` 冒烟路由，用假 `SourceHttp` 走 core 的 `EhFavoritesApi`：

```
[smoke] eh-fav addUrl=https://e-hentai.org/gallerypopups.php?gid=4382956&t=abc&act=addfav
        addForm=favcat=3&favnote=&apply=Apply+Changes&update=1
[smoke] eh-fav removeUrl=https://e-hentai.org/gallerypopups.php?gid=4382956&t=abc&act=deletefav
         removeForm=apply=Apply+Changes slot=3
```

- 选夹 3 → `act=addfav`，表单 `favcat=3`；
- 移出 → `act=deletefav`，表单里**没有 favcat**；
- `favoriteSlot` 从 `<option value="3" selected>` 读出 `3`。

菜单三张实拍：

| 路由 | 看到什么 |
| --- | --- |
| `eh-fav` | 10 个夹 `Favorites 0..9`，`Favorites 2 ✓`（probe 传的当前夹） |
| `eh-fav-guest` | 网络项置灰「网络收藏夹（需登录）」+「网络收藏夹需要登录，当前只切换本地收藏」 |
| `eh-fav-nh` | nhentai 只有单行「本地收藏 / 移出网络收藏」，没有 10 夹 |

「移出网络收藏」排在 10 个夹之后，截图里在滚动区下方（`eh-fav.png` 只到 Favorites 9），
代码路径是 `networkSlot != null` 时插一行，nhentai 那张证明这一行本身渲染正常。

限制不变：真账号链路仍然挂账。
