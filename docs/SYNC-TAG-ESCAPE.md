# `SIMPLE_TAGS` 指数级反斜杠：根因与修复（2026-12-08）

## 1. 症状

设备（5558）的库里有这么一行：GID 4381014 的 `SIMPLE_TAGS` 是 **2,359,482 字节的连续反斜杠**。

后果不是「标签难看」，而是**整个同步崩死**：

```
SQLiteBlobTooBigException: Row too big to fit into CursorWindow requiredPos=…, totalRows=…
```

`GalleryDao.list()` 是 `SELECT * FROM GALLERIES`，SQLite 的 CursorWindow 默认 2 MB，
**一行超限就让整表读取失败**，于是同步连别的行也读不到。

仓库先做了防御（`syncGalleryRows` 失败时改用截断 64 KB 的 `listForSync()`、
`syncUpsertGallery` 只读 `GID_TEXT` / `COUNT(*)` 不整行读），让同步不至于被一行脏数据拖死。
但根因在写入路径上，不修的话脏行还会继续产生。

## 2. 根因：自己解 JSON，只剥了外层的引号

`app/src/main/kotlin/com/hippo/ehviewer/sync/EhSyncStore.kt` 里解 payload 的辅助函数原来是：

```kotlin
// 错：toString() 返回的是 JSON 编码形态（带转义、带引号），trim('"') 只去掉外层引号，
// \" 和 \\ 这类转义原样留在字符串里
private fun JsonObject?.stringOf(key: String): String? =
    this?.get(key)?.let { if (it is JsonNull) null else it.toString().trim('"') }
```

于是含反斜杠的标签/标题每同步一轮就多一层转义：

| 轮次 | 落库的值 | 反斜杠个数 |
|---|---|---|
| 0 | `artist:a\b` | 1 |
| 1 | `artist:a\\b` | 2 |
| 2 | `artist:a\\\\b` | 4 |
| 3 | `artist:a\\\\\\\\b` | 8 |
| 20 | … | ≈ 100 万 |

`2,359,482` 字节约等于 21 轮同步之后的样子——和「每天同步一次、用了三个星期」的节奏对得上。

**修法是别自己解码 JSON**，交给序列化库：

```kotlin
internal fun JsonObject?.stringOf(key: String): String? = this?.get(key)?.let {
    when {
        it is JsonNull -> null
        it is JsonPrimitive -> it.content      // content 负责还原转义
        else -> it.toString()
    }
}
```

`longOf` 同样改成 `jsonPrimitive.content.toLongOrNull()`。

## 3. 回归测试

`app/src/test/kotlin/com/hippo/ehviewer/sync/SyncPayloadDecodeTest.kt`（7 条）：

- 普通字符串往返稳定；
- 含引号的标签往返后是原样（不是 `\"`）；
- **含反斜杠的标签连过 25 轮同步，值与长度都不变**；
- 对照组：同一份输入走五轮**旧写法**，反斜杠必须翻到 32 个、长度至少翻倍
  ——把病根钉在测试里，免得以后有人「优化」回 `toString().trim('"')`；
- 标题里反斜杠 + 引号混着也稳定；
- 数字字段照常解析、缺字段走默认值、`JsonNull` 当没有该字段。

## 4. 已有脏行的一次性修复

光修写入路径不够：库里那行 2.35 MB 的还在，同步照样会被它拖死（只是退化到截断读）。

`GalleryDao.clearOversizedSimpleTags(maxBytes)`：

```sql
UPDATE GALLERIES SET SIMPLE_TAGS = NULL WHERE LENGTH(SIMPLE_TAGS) > :maxBytes
```

- 启动时跑一次（`EhApplication.onCreate` 的 IO 块里 `EhDB.resetOversizedSimpleTags()`），
  阈值 64 KB——正常标签几 KB，超到这个量级只可能是脏数据；
- 为什么是**置空**而不是截断：截断会留一截反斜杠进去，标签是站点元数据，
  下次打开详情会重新拉；留半截脏字符串比空更糟（搜索会命中一堆 `\\\\`）；
- 幂等，开销是一次带 WHERE 的 UPDATE，跑不出东西就什么都不写；
- 清了几行会打日志：`resetOversizedSimpleTags: 清掉 N 行超长标签（> 65536 字节）`。

## 5. 已知限制

- 这次没有设备可验（5556 报废、5554/5558 在质检和仓库手上），只有单测与构建；
  设备上要看的是：启动后日志出现上面那行（如果真有脏行）、同步不再抛
  `SQLiteBlobTooBigException`、`SELECT * FROM GALLERIES` 能整表读。
- 标签被清空的那几本在「重新拉到详情」之前，按标签搜索会搜不到它。
- `galleryPayload` 的 `tags` 用字面量 `\n` 当分隔符（`joinToString("\\n")`），
  和读取端成对、历史 payload 也这么存，这轮**没有动**它：改分隔符会让旧 payload 解析错位。
