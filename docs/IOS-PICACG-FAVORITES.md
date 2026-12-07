# iOS：哔咔网络收藏

对齐渔夫的 Android 版（`3331d52` 那一笔 + 后面补的收藏列表）。core 的接口已经在
`PicacgSource.setFavorite / favoriteState / favorites` 里，iOS 只接 UI 和平台差异。

## 1. 两条轴（和 Android 同一语义）

| 轴 | 存在哪 | 谁管 |
| --- | --- | --- |
| 本地收藏 | `LocalFavoritesStore`（五站共用，iOS 不碰 Room） | 详情页菜单「本地收藏」一行 |
| 网络收藏 | 哔咔服务端（`comics/<id>/favorite` / `unfavorite`） | 详情页菜单「加入 / 移出网络收藏」 |

**两条互不影响**：本地收藏过的，网络侧可以没收藏；网络收藏了，本地没点也不影响。
按钮文案取「或」——`localFav || netFav` 就显示「已收藏」。

哔咔没有夹子，所以菜单就是一行开关（复用 `FavoriteMenu` 的 `canToggleSingle` 分支，
和 nhentai 同一个形态）。

## 2. 入口与状态

- **顶栏**「收藏 / 已收藏」→ 打开菜单（和 Android 同一位置）；
- **底部**那颗按钮在哔咔上也是「开菜单」，不再直接切本地——否则网络那一轴永远看不见；
- 其它源（hitomi / 绅漫）行为一点没变：底部按钮仍是直接切本地收藏。

未登录（`IosPicacg.signedIn()` 为假）：网络那一行**置灰**，下面写
「网络收藏夹需要登录，当前只切换本地收藏」，点不动。判据是 core 抛的
`SourceException.Unauthorized`（哔咔用信封 `code=1005`，不是 HTTP 401）。

失败不假装成功：`setFavorite` 抛错时行文案**不动**，菜单里写「网络收藏失败：…」
（`FavoriteMenu` 新增的 `networkError` 参数），日志 `[fav] picacg network failed: …`。

## 3. 收藏列表页

抽屉里哔咔多一项「网络收藏」，进 `PicacgFavoritesScreen`：

| 项 | 做法 |
| --- | --- |
| 分页 | `favorites(page)`，`hasMore` 为真时底部给「加载更多（第 N 页）」，一次一页（`page + 1`） |
| 空态 | 「网络收藏是空的」+「在详情页点『收藏 → 加入网络收藏』会出现在这里」 |
| 失败 | 错误文案 + 重试按钮（`Unauthorized` 时就是「需要登录」那条） |
| 刷新 | 从详情返回时列表页是重新组合的，`LaunchedEffect(Unit)` 重拉；不需要刷新令牌 |
| 取消后返回 | 走上面同一条路：详情里移出网络收藏 → 返回 → 列表重拉，那本消失 |

列表只显示**真收藏过的**：core 的假数据 `favoritesBody()` 按收藏集合过滤（渔夫特意改成这样），
所以「取消完还在列表里」这种假绿在这里能验出来。

## 4. 假数据开关

| 开关 | 作用 | 用来验 |
| --- | --- | --- |
| `PicacgFake.signedOut = true` | 假会话变未登录，需要登录的路径回 `code=1005` | 菜单置灰 + 文案、列表失败 + 重试 |
| `PicacgFake.resetFavorites()` | 清空假收藏集合 | 空态 |
| `PicacgFake.failFavorite = true` | 收藏接口回 1005 | 失败不假装成功（菜单里的错误行） |

`IosPicacg.signedIn()` 在假数据模式下读的就是 `PicacgFakeSession.signedIn`（= `!PicacgFake.signedOut`），
所以这个开关一翻，界面立刻跟着变。

## 5. 冒烟路由（假数据，不联网）

| 路由 | 干什么 | 判据 |
| --- | --- | --- |
| `picacg-fav-menu` | 详情 → 菜单 | 「本地收藏」+「加入网络收藏」两行 |
| `picacg-fav-add` | 菜单 → 1.2s 开菜单 → 3.7s 点加入 → 6.2s 关菜单 | 三张连拍：加入前 / 移出后 / 关菜单后顶栏「已收藏」 |
| `picacg-fav-signedout` | 正常进详情 → 2s 后把假会话翻成未登录 → 开菜单（模拟「会话过期」） | 网络行置灰 + 「需要登录」文案 |
| `picacg-fav-list` | 预置 3 本收藏 → 开列表 | 3 张卡 |
| `picacg-fav-list-empty` | 清空后开列表 | 空态文案 |
| `picacg-fav-list-signedout` | 一开始就未登录，直接开列表 | 失败文案 + 重试按钮 |
| `picacg-fav-refresh` | 预置 3 本 → 开列表 → 4s 自动进第一本 → 1.5s 移出 → 返回 | 两张连拍：3 张卡 → 2 张卡 |

`fav_seq` 是 workflow 里新加的小函数：一次 launch、按时间点连拍多张，再报 PID 存活。
`picacg-fav-add` 和 `picacg-fav-refresh` 用它——这两条要的是「同一个进程里的前后变化」，
一条路由一张截图看不出来。

## 6. CI 与实拍

- 全量：[run 47808295699](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47808295699) SUCCESS，
  63 条路由 `ALIVE=63 / GONE=0 / UNKNOWN=0`。产物 `out/fav3/`（上一轮 63 条的产物在 `out/fav2/`）。
- 编译门禁：[run 47808291976](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47808291976) SUCCESS
  （自动触发，17 分钟，见下面第 7 节）。

| 画面 | 文件 | 判据 |
| --- | --- | --- |
| 菜单：加入前 | `out/fav3/picacg-fav-menu.png` | 顶栏「收藏」，菜单「本地收藏」+「加入网络收藏」 |
| 菜单：加入后 | `out/fav2/picacg-fav-menu.png` | 顶栏「已收藏」，菜单「移出网络收藏」 |
| 菜单关闭 | `out/fav3/picacg-fav-added.png` | 顶栏「已收藏」 |
| 未登录菜单 | `out/fav3/picacg-fav-signedout.png` | 「网络收藏夹（需登录）」置灰 + 「需要登录，当前只切换本地收藏」 |
| 列表 3 项 | `out/fav3/picacg-fav-list.png` | 3 张卡（48 / 54 / 60 页） |
| 空态 | `out/fav3/picacg-fav-list-empty.png` | 「网络收藏是空的」+ 引导文案 |
| 列表失败 | `out/fav3/picacg-fav-list-signedout.png` | 「哔咔需要登录后才能浏览…」+ 重试 |
| 取消后返回 | `out/fav3/picacg-fav-refresh-before.png` → `picacg-fav-refresh-after.png` | 3 张卡 → 2 张卡（48 页那本消失） |

日志（同一份 `ios-diag.log`）：

```
[fav] picacg menu open loggedIn=true net=false local=false   # 菜单打开时的两条轴
[fav] picacg network=true id=000000640000000000000000        # 加入网络收藏
[fav] picacg menu open loggedIn=false                        # 会话过期后置灰
[fav] list failed page=0: 哔咔需要登录后才能浏览，先去设置里登录账号
[fav] list page=0 got=3 total=3 hasMore=false                # 预置 3 本
[fav] picacg network=false id=000000640000000000000000       # 详情里移出
[fav] list page=0 got=2 total=2 hasMore=false                # 返回列表已经只剩 2 本
```

**说明一处**：「加入后」那一帧（`out/fav2/`）来自上一轮（run 47793110639）——那一轮第二张截图
卡在 6.2s、菜单已经关了，只有第一张拍到了「移出网络收藏」。这一轮只改了未登录两条路由和截图时刻，
菜单/收藏这条轴的代码一行没动，所以那张图仍然对应当前代码。workflow 的连拍时刻已改成 3s / 2s / 6s，
下一轮起三张都会在预期的时刻。

## 7. CI 编译门禁（.github/workflows/ios-compile-check.yml）

`core/**` / `shared/**` / `iosApp/**` 有改动时自动跑，不跑 63 条路由，只做：

```
framework 编译 → XcodeGen → xcodebuild → 装模拟器 → 起 picacg-gate（纯本地假数据）→ kill -0
```

实测 [run 47793019746](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47793019746)
**17 分钟**（09:44:23Z → 10:01:31Z），`PROCESS_ALIVE pid=18496`；之后每次推 `shared/**` 都会自动触发。
目的只有一个：枚举/密封类没补分支、commonMain 用了 `java.*` 或 JVM 版 `@Volatile` 这类问题在编译期就红，
不用等 70 分钟的全量冒烟。

## 8. 已知限制

- 「加载更多」是按钮不是滚到底自动加载：假数据只有一页，自动加载在假数据上验不出来，
  不做没证据的功能。
- 真账号链路没验（假数据 + 假会话），真实 `unfavorite` 路径要等账号到位逐条复验（和 Android 一样的挂账）。
- 网络收藏列表的封面走 `HeaderImage`（`SourceGridCard`），哔咔假图的 `fake-image:` 能显示；
  真图的 `fileServer` 头要等真账号再确认一次。
