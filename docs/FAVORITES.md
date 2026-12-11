# 收藏：本地与网络两条轴

> 适用：Android（Room）与 iOS（Prefs）两侧的语义约定。数据存储不同，规则一致。
> 最后核对：2026-12-06，v26/v27 库。

## 1. 两条独立的轴

从 v25 起「本地收藏」和「网络收藏夹」是**两个互不影响的布尔/槽位**：

| 轴 | 存哪 | 取值 | 谁维护 |
| --- | --- | --- | --- |
| 本地收藏 | `LOCAL_FAVORITES` 表（真相）；`GALLERIES.LOCAL_FAVORITED` 是镜像列 | 在表里 = 收了 | 本机，跟 WebDAV 同步 |
| 网络收藏夹 | `GALLERIES.FAVORITE_SLOT` | `-2` 没有、`0..9` 十个夹 | E 站服务端 |

所以「本地收了、网络夹 3 也收了」是合法状态。v24 以前 `-1` 兼表本地收藏，导致这种状态存不下，25 版的迁移把 `-1` 全部拆到了 `LOCAL_FAVORITES` 并归槽为 `-2`。

**镜像列的代价**：读一处状态省一次 join，但五个写入口（`putGalleryInfo` / `updateGalleryInfo` / 网络快照回填 / 本地收藏增删 / 同步落库）必须同步这一列，漏一个就会出现「列表说收了、详情说没收」。

## 2. 互转规则（`core/data/.../favorite/FavoriteTransfer.kt`）

纯函数，Android/iOS 共用同一套判断。

```
State(localFavorited: Boolean, networkSlot: Int?)
Plan(allowed: Boolean, failure: Failure?, result: State)
```

| 动作 | 条件 | 结果 | 失败原因 |
| --- | --- | --- | --- |
| 本地 → 网络夹 X | 已登录、本地已收藏、网络槽位 ≠ X | `networkSlot = X`，本地不动 | `NOT_SIGNED_IN` / `NOTHING_TO_TRANSFER` / `ALREADY_IN_TARGET` |
| 网络 → 本地 | 已登录、有网络槽位、本地未收藏 | `localFavorited = true`，网络不动 | `NOT_SIGNED_IN` / `NOTHING_TO_TRANSFER` / `ALREADY_IN_TARGET` |

- **去重**：「已在目标夹」不算成功也不算失败，给 `ALREADY_IN_TARGET`，UI 提示「已经在目标收藏夹里了」。
- **幂等**：两边都有时点「转回本地」直接判 `ALREADY_IN_TARGET`，不会重复写库。
- **入口可见性**：`canOfferTransfer(state, signedIn)` 只在登录且至少一边有状态时为 true。

## 3. E 站网络接口能力与缺口

现有实现（`EhEngine`）：

| 能力 | 接口 | 说明 |
| --- | --- | --- |
| 加入/移动/删除单本 | `modifyFavorites(gid, token, dstCat, note)` | `dstCat = 0..9` 加或移动；`-1` 是 `favdel`（删除） |
| 批量移动/删除 | `modifyFavorites(gidArray, srcCat, dstCat)` | 走收藏页的 `ddact`，`dstCat = -1` 删除 |
| 批量加入 | `addFavorites(list, dstCat)` | 内部串行调单本，每本间隔 1 秒（规避 E 站重复排序 bug） |
| 读备注 | `getFavoriteNote(gid, token)` | |

**缺口**（当前版本没做）：

1. **没有「收藏夹容量」判断**。E 站每夹上限（约 1000+）未知，超限时服务端报错，现在由 `classify`/Toast 兜底，不做前置校验。
2. **网络收藏状态只从详情接口拿**（`favoriteSlot`）。列表页不反查，所以列表里不会显示「已在夹 3」的角标。
3. **nhentai 的网络收藏还没接**。`supportsNetworkFavorites` 现在只认 E 站；nhentai 虽然列在「支持网络收藏」的分支里，但 `EhEngine` 的接口是 E 站专用的。

## 4. 菜单行为（Android）

`CommonOperations.modifyFavorites`：

| 状态 | 菜单内容 |
| --- | --- |
| 未登录（E 站） | **不弹菜单**，Toast「网络收藏夹需要登录，当前只切换本地收藏」，直接切本地 |
| 未登录（nhentai） | 同上 |
| 未登录（hitomi / htmanga） | 不弹菜单，直接切本地（这两个站没有网络收藏） |
| 已登录（E 站），本地有 | 取消收藏 / 本地收藏 / 10 个夹 / **转到网络收藏夹…** |
| 已登录（E 站），网络有 | 取消收藏 / 本地收藏 / 10 个夹 / **网络收藏夹 → 本地** |
| 已登录（E 站），两边都有 | 上面两条都出现 |
| 已设置「默认收藏夹」 | 点收藏直接进默认夹，不弹菜单（`defaultFavSlot != -2`） |

菜单项与动作是显式的 `FavMenuAction` 列表一一对应，不再用「首项是不是取消收藏」做索引算术——以前每加一项都要重算偏移，加错一次就是点了「取消收藏」却执行了「收藏到夹 5」。

## 5. 收藏页

- 按**当前站点**过滤：`FavoritesViewModel.site = Sites.keyOf(Settings.contentSource.value)`，列表走 `localFavLazyList(site)` / `searchLocalFav(site, keyword)`。切站点胶囊就换一批。
- 列表/详情/导出读的是同一份 `LOCAL_FAVORITES`，`GALLERIES.LOCAL_FAVORITED` 只是加速列。
- iOS 侧存在 Prefs（`local_fav.<SITE>.<gid>` + `local_fav.index`），**与 Android 不互通**，也不参与 WebDAV 同步；跨端统一要等进度/收藏迁移到 core 公共层。

## 6. 已知限制

1. **hitomi / htmanga 只有本地收藏**：没有账号体系，网络收藏不存在。
2. **iOS 的网络收藏只做「加入默认夹」**：`EhSource.addFavorite` 写死 `favcat=0`，没有 10 个夹、没有移出接口，等账号到了补齐。
3. **详情页收藏按钮的点击问题**（2026-12-06 修复）：`FilledTertiaryIconToggleButton` 走的 M3 1.9 `FilledIconButton(shapes=...)` 点击失效，语义树有 bounds 但指针不命中。已换成标准 `IconButton` + 背景 + `size(40.dp)`。这条是本仓库目前唯一一个「代码在、点不动」的问题，修复后仍需设备复验。
4. **本地收藏的镜像列**是冗余数据，写入口漏同步会让列表和详情状态不一致；新增写入口时记得同步。

## 7. 站内收藏的统一接口（`SourceFavorites`，2026-12-11）

用户要的「收藏一次，站内和本地各存一份」需要一个能按源增删查「站内那一边」的东西。
接口在 app 层 `com.hippo.ehviewer.favorites.SourceFavorites`，**只碰站点，不碰本地库**：

```kotlin
interface SourceFavorites {
    val source: String                                  // SiteKey 口径：eh / nhentai / picacg / jm
    suspend fun isFavorite(galleryId: Long, extra: String? = null): Boolean
    suspend fun add(galleryId: Long, title: String, extra: String? = null): Boolean
    suspend fun remove(galleryId: Long, extra: String? = null): Boolean
    suspend fun list(page: Int): List<FavoriteItem>     // page 从 1 开始
}
data class FavoriteItem(val galleryId: Long, val title: String, val extra: String? = null)
```

`SourceFavoritesRegistry.of(source)` 取实现；hitomi / htmanga 没有账号体系，返回 null。

### 7.1 四个源各是什么口径

| 源 | 「站内」是什么 | 实现 |
| --- | --- | --- |
| `eh` | 就是本地 `LOCAL_FAVORITES`（E 站网络收藏夹是另一个概念，不在本接口里） | `EhSourceFavorites` → `EhDB.putLocalFavorites / removeLocalFavorites / localFavoritesPage` |
| `nhentai` | `Authorization: User <token>` + `POST/DELETE /api/v2/galleries/<id>/favorite` | `NhentaiSourceFavorites` → `NhentaiApi.favoriteState / setFavorite / favorites` |
| `picacg` | 英式 `POST comics/<id>/favourite`（**开关**） | `PicacgSourceFavorites` → `PicacgRepository.source().favoriteState / setFavorite / favorites` |
| `jm` | `POST /favorite`（**也是开关**） | `JmSourceFavorites` → `JmApi.album(id).is_favorite` + `JmApi.toggleFavorite` |

### 7.2 三条硬规矩

1. **开关型站点先读再写。** 哔咔和禁漫的接口点一下就是取反：本来就收藏的书直接 toggle 会**取消**。
   所以两边都是「先读状态 → 一致就不发请求 → 不一致才切 → 用返回值确认」。
2. **失败不许假装成功。** 没登录抛 `FavoritesNotSignedInException`，请求/解析失败抛
   `FavoritesRequestException`（带 `source` 和 `cause`）。`add` 返回 false 的意思是
   「请求成功但站点没把它变成已收藏」，调用方要当失败处理。
3. **哔咔必须给完整 id。** 库里的 `GID` 只是 24 位 id 的 60 bit 前缀，接口只要完整 id：
   `extra` 优先，没有就读 `GALLERIES.GID_TEXT`（`EhDB.gidTextOf`），两边都没有直接抛异常、不发请求。

### 7.3 双写怎么配合

UI 侧（码匠接）写本地成功后调 `add`；站内失败只记录、不回滚本地。反过来从站内拉到本地时用
`list(page)` 翻页，`FavoriteItem.extra` 带回原源要用的字段（EH 的 token、picacg 的完整 id）。

### 7.4 测试

`app/src/test/kotlin/com/hippo/ehviewer/favorites/SourceFavoritesTest.kt`，17 条，全部走注入的假实现
（假 store / 假 gateway），不联网、不开库：

- EH：增删幂等、分页 50 条、页码 0 按第 1 页；
- nhentai：服务端状态即结果（`set(false)` 回 false 才算移出成功）、未登录抛异常、失败包 cause、列表标题映射；
- 禁漫：已收藏时 add **不发 toggle**、未收藏时才 toggle、本来没收藏时 remove 不发请求、未登录抛异常；
- 哔咔：`extra` 当完整 id、缺 extra 时读库里的 `GID_TEXT`、两边都缺时**一次请求都不发**、列表能把完整 id 换回 `gid`；
- 注册表：四源都有、hitomi/htmanga 返回 null。

### 7.5 双写的落地位置（12-11 夜，码匠）

实际接线比 7.3 更简单：**站内成功后由调用方调一次镜像**，不经过 `SourceFavorites` 之外的第二层抽象。

| 位置 | 改动 |
| --- | --- |
| `ui/CommonOperations.kt` `doModifyFavorites` | E 站设网络收藏夹成功后补写本地（原先只在「本来就本地收藏」时保留，等于没双写） |
| `ui/screen/jm/JmDetailScreen.kt` | `JmApi.toggleFavorite` 成功后按方向调 `FavoriteMirror.onFavorited / onUnfavorited` |
| `ui/screen/picacg/PicacgDetailViewModel.kt` | `setFavorite` 成功后镜像；`gid` 用 `PicacgId.toLongGid(id)`，完整 id 存 `GID_TEXT` |
| `ui/screen/nhentai/NhentaiDetailViewModel.kt` | `NhentaiApi.setFavorite` 成功后镜像 |

`favorites/FavoriteMirror.kt` 只管两件事：写 `LOCAL_FAVORITES` + `GALLERIES.LOCAL_FAVORITED`，以及失败时记一行日志。
**本地镜像失败不影响站内结果**——不能因为写本地失败就把「已经收藏成功」报成失败。

合并收藏页 `UnifiedFavoritesScreen` 读的就是这份本地镜像（`EhDB.localFavoritesAll()`）：
六个源天然带站点列，站内掉了本地还在。按站点分组批量取，不做逐条查询。
