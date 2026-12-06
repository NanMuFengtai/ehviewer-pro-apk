# 换源重搜（第四批）设计

状态：**已实现（Android）**。落地口径见第 10 节；iOS 由果匠按 `SearchTermParser` + `QueryMapping` 的纯函数接。

## 0. 一句话

搜索结果页加「换源重搜」：把当前搜索词按各源语法映射后，在 E / N / H 三个源里重搜。
**一次只展示一个源的结果**，卡片带来源角标；映射不了的明确说「不支持」，不返回空列表假装没结果。

## 1. 入口放哪

- **搜索结果页顶栏**：有 `appliedQuery` 时显示 `⇄ 换源` 按钮，点开是一行 `E / N / H` 源 chip，当前源高亮，点另一个源立即用同一个词重搜。
- **详情页不放**。详情页的「换源」语义是「找同一作品」，属于跨源匹配，和关键词重搜不是一回事，第四批后半单独做。
- **抽屉里的 SiteSwitcher 不复用**：那个是全局默认站点（写 `Settings.contentSource`）。换源重搜**不改全局站点**，只是本次搜索临时换源；退出搜索/回列表仍回原站。
- v1 不做长按手势入口，避免和「长按卡片」冲突。

## 2. 查询模型（core 共用）

用户输入原样保留（只 trim），解析成：

```kotlin
data class SearchTerms(
    val positive: List<String>,   // 普通词或 "ns:value"（value 里可以有空格）
    val negative: List<String>,   // "-term"
    val language: String?,        // language:xx 单独拿出来
)
```

解析规则：
- `ns:value` 的 value 一直到结尾都算同一词（`female:sole female` 是一个词），但整串里有 `-排除` 或多于一个冒号时退回空格分词；
- `-term` 是排除；`_` 当空格；大小写不敏感（保留原文用于显示）；
- 纯数字（5–10 位）单独识别成「编号」，不参与文本搜索。

落点：`core/common/.../source/search/SearchTermParser.kt`（Android/iOS 共用纯函数）。
**hitomi 现有的 `HitomiIndex.parseTerms` 改为调用它**，不复制第二份；现有 11 条 hitomi 单测继续兜底。

## 3. 各源映射表

| 用户输入 | E 站（f_search 直传） | nhentai（v2 search） | hitomi（core） |
| --- | --- | --- | --- |
| 普通词 `big breasts` | `big breasts` | `big breasts` | b-tree + female/male 回退（现状） |
| `tag:x` | `tag:x` | 降级为 `x`，顶部提示 | tag nozomi / b-tree |
| `female:x` / `male:x` | 直传 | 降级为 `x`，提示 | 标签 nozomi（`female:x`） |
| `artist:` / `group:` / `series:` / `character:` | 直传 | 降级为 `x`，提示 | 对应 nozomi；`parody:`→`series` |
| `language:xx` | 直传 | **不支持**（v2 无语言过滤） | `index-xx.nozomi` |
| `-term` | 直传（E 支持负词） | **不支持** → 客户端过滤前 N 页 | 交集后减掉 |
| 纯数字 `4380650` | 当前源当 gid 直跳详情 | 同左（nhentai id） | 同左 |
| 换源时遇到纯数字 | 提示「编号只在当前源有效」，不重搜 | 同左 | 同左 |

约定：
- E 站和 hitomi 原生吃命名空间语法，直接传；
- nhentai 只有关键词，`ns:value` 一律降级成裸词，并在结果头显示**「nhentai 不支持 `female:` 过滤，已按关键词搜索」**；
- 不支持 ≠ 空结果：结果区直接显示不支持原因，不给「没找到」。

## 4. 跨源状态

- **换源从第 1 页开始**：各源排序、分页、去重规则都不同，页码不可比。
- 同一次搜索会话内按源缓存 `Map<SourceId, SourceState(items, page, hasMore, scrollIndex)>`；切回原源恢复列表和页码，**进程重启丢弃**。
- 滚动位置不跨源继承（内容不同），切回原源时恢复自己的 scrollIndex。
- 搜索词在换源时保留；清空搜索框即退出「换源态」，chip 行隐藏。

## 5. 来源标注 / 防串

- 结果列表**一次只装一个源**，不做多源混排（第一批不做聚合）。
- 卡片左上角加源角标 `E / N / H`；标题栏显示「搜「xxx」· hitomi」。
- Compose `key` 用 `"$sourceId:$id"`，避免两站同 id 复用错卡片。
- 点卡片仍进各自源的详情页/阅读器，不跨源跳。
- 换源重搜不写历史/收藏，不改全局站点。

## 6. UI

```
[⇄] 搜「female:sole female」 · hitomi        ← 顶栏标题+来源
   [ E ] [ N ] [ H ]                         ← 源 chip，当前高亮
   ┌──────┬──────┬──────┐
   │ 封面 │ 封面 │ 封面 │  每张左上角 E/N/H 角标
```

- 加载中：保留旧结果，顶部细进度条；不白屏。
- 失败：按源文案（hitomi 复用 `hitomiErrorText`，E/N 用现有错误串）+ 重试按钮 + 「换个源试试」。
- 空结果：「hitomi 里没找到「xxx」」+ 源 chip 引导。
- 不支持：「nhentai 不支持 language 过滤」+ 建议源。
- 换源连点去抖 500ms。

## 7. 落点与接口

| 层 | 文件 | 内容 |
| --- | --- | --- |
| core/common | `source/search/SearchTermParser.kt` | 新：上面的解析器（纯函数） |
| core/common | `source/hitomi/HitomiIndex.kt` | 改：`parseTerms` 委托给 parser，行为不变 |
| app | `ui/screen/research/QueryMapping.kt` | 新：`SearchTerms + SourceId → MappedQuery(ok/unsupported)` 纯函数；E/N/H 三条映射 |
| app | `ui/screen/research/SourceResearchBar.kt` | 新：顶栏 chip + 角标 |
| app | `ui/screen/hitomi/HitomiListScreen.kt`、`ui/screen/nhentai/*`、E 站列表 | 改：搜索态接入 chip 行与按源重搜 |
| app | `Sites.kt` / 现有列表 ViewModel | 复用，不改数据层 |

不改 `core/data`、不改 reader；nhentai 的降级只发生在 app 层（它是 app 私有实现）。

## 8. 测试

**core 单测（`SearchTermParserTest`，≥10 条）**
普通词、多词、负词、`female:sole female`（空格属于 value）、`artist:fei`、`language:chinese`、大小写、下划线、空串、纯数字、未知命名空间。

**app 单测（`QueryMappingTest`，≥12 条）**
E/N/H ×（普通词 / 命名空间 / language / 负词 / 纯数字 / 不支持组合），断言：
- E 直传原文；
- N 的 `female:` 降级为裸词并带 `degraded` 标记；
- N 的 `language:` 返回 `Unsupported`；
- 数字在非当前源返回 `Unsupported(idOnlyInSource)`。

**UI 手测清单**
1. 搜 `female:sole female` → H 出结果 → 切 E 出结果 → 切 N 出降级结果 + 提示；
2. 搜 `language:chinese` → E/H 出结果，N 显示不支持；
3. 换源后退出搜索，`Settings.contentSource` 未变、侧栏还是原站；
4. 断网时按源显示对应错误与重试；
5. 切回原源恢复列表和页码；
6. 角标、标题来源、Compose key 无串味。

## 9. 风险 / 限制

1. nhentai 无命名空间、无语言过滤，只能降级并明示，结果会比 E/H 宽；
2. E 站搜索有频率限制，换源连点必须去抖；
3. hitomi 国内需要代理，失败文案单列；
4. 各源排序不同，**不做合并去重**，「同一作品」识别留到后半；
5. v1 不做跨源收藏/历史联动。

## 10. 验收（对应码匠的第四批）

- `female:sole female`：E、H 有结果；N 降级结果 + 明确提示；
- `language:chinese`：E、H 有结果；N 明确「不支持」；
- 换源不改全局站点；退出搜索回原站；
- `SearchTermParserTest` + `QueryMappingTest` 全绿；`testDebugUnitTest`、`assembleDebug` 通过；
- 手测清单 6 条全过。

## 11. 实现口径（2026-12-06）

按本文落地时定下的几个细节，和上面的设计不完全一样的地方以这里为准：

1. **解析器**：`core/common/.../source/search/SearchTermParser.kt`，纯函数，`parse(text, namespaces, knownLanguages)`。
   hitomi 的 `HitomiIndex.parseTerms` 只剩一层包装（语言校验 + 规范化），不再有第二份分词逻辑。
2. **入口**：三个列表页搜索态右上角一个 `⇄`，点开是本页（`SourceResearchScreen`），顶栏标题「搜「x」· 源」，
   下面一行 E/N/H chip。之所以单独一页而不是在三个列表页各塞一套：
   三个源的列表实现（Paging / 自己维护 / core SourcePage）差异太大，同页托管才能保证「按源缓存 + 切回恢复页码」这套语义一致。
3. **nhentai 的 `-排除`**：设计里提过「客户端过滤前 N 页」，v1 没做——直接判 `Unsupported(NEGATIVE_TERM)` 并提示换 E/H。
   客户端过滤会改变结果集语义（过滤后的「第 N 页」不可比），不如说清楚。
4. **`language:` 到 nhentai**：判 `Unsupported(LANGUAGE_FILTER)`，不发请求，不给空列表。
5. **纯数字**：`SearchTermParser.looksLikeGalleryId`（5～10 位）；换源时判 `Unsupported(GALLERY_ID)`，
   在本源仍按 id 直达详情。
6. **core 契约的加法**（两处，都是新增，不改老行为）：
   - `SourceCapability.LANGUAGE_FILTER`：源是否支持语言过滤；
   - `SourceException.Unsupported(capability, message)`：`message` 可空，带自定义说明（如「hitomi 不支持的语言代码「chine」」）。
7. **非法语言码**：`language:chine` 现在报「不支持的语言代码」，不再拼 `index-chine.nozomi` 撞 404 报「内容不存在」。
   判断在 `HitomiSource.list` 的 SEARCH 分支，命中 `HitomiTerms.invalidLanguage` 就抛 `Unsupported(LANGUAGE_FILTER, ...)`。
8. **绅士漫画（htmanga）**：研究页第 4 个 chip「漫」；它只有关键词搜索，`ns:value` 降级成裸词并提示，`language:` 与 `-排除` 判不支持（2026-12-06 加）。
9. **状态**：`SourceListState` 每源一份（items / page / hasMore / scrollIndex / MappedQuery），
   只活在这次的 ViewModel 里；进程重启丢弃。换源去抖 500ms。

