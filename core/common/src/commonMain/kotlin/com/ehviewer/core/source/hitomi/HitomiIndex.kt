package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.SourceException
import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.encodeUtf8

/** 搜索词拆出来的正负项，以及 `language:` 指定的语言。 */
internal data class HitomiTerms(
    val positive: List<String>,
    val negative: List<String>,
    val language: String? = null,
)

/** b-tree 节点：keys 升序，每个 key 对应一个 data 段，children 是 17 个子节点地址。 */
internal class HitomiNode(
    val keys: List<ByteArray>,
    val dataRanges: List<LongRange>,
    val children: List<Long>,
) {
    fun isLeaf(): Boolean = children.all { it == 0L }
}

/**
 * hitomi 的 b-tree 搜索索引。
 *
 * 索引分两个文件：`galleries.{ver}.index`（节点）和 `galleries.{ver}.data`（id 列表），
 * 都只按 Range 读需要的片段；key 是 sha256(term) 前 4 字节。
 * 节点读一次缓存一次，否则一次搜索要发几十个重复请求。
 */
internal class HitomiIndex(private val api: HitomiApi) {
    private val nodeCache = TtlCache<String, HitomiNode>(NODE_CACHE_SIZE, Long.MAX_VALUE)
    private val dataCache = TtlCache<String, List<Long>>(DATA_CACHE_SIZE, Long.MAX_VALUE)

    /** b-tree 的裸词查询结果（升序，不做 female/male 回退）。 */
    internal suspend fun lookupPlain(term: String, domain: String): List<Long> =
        lookup(normalizeTerm(term), domain, api.version()).sorted()

    /** 单个逻辑词条的全部 id（升序）。带命名空间的前缀走对应索引，裸词走 b-tree。 */
    suspend fun idsForTerm(term: String, language: String): List<Long> {
        val normalized = normalizeTerm(term)
        if (normalized.isEmpty()) return emptyList()
        val domain = api.domain()
        splitNamespace(normalized)?.let { (namespace, value) ->
            return namespacedIds(namespace, value, domain, language)
        }
        val version = api.version()
        val plain = lookup(normalized, domain, version).sorted()
        if (plain.size >= PLAIN_TERM_FULL) return plain
        // 纯名字在索引里常常只剩一两条残条，真正的标签在 female:/male: 命名空间下。
        // 用户直接输 "big breasts" 时，把两个命名空间并进来，否则搜索结果只有一本。
        val merged = plain.toMutableSet()
        for (namespace in listOf("female", "male")) {
            val prefixed = tagIds("$namespace:$normalized", domain, language)
            if (prefixed.isNotEmpty()) {
                merged.addAll(prefixed)
                if (merged.size >= PLAIN_TERM_FULL) break
            }
        }
        return merged.sorted()
    }

    /**
     * 命名空间词条：先走站点自己的 nozomi（artist/series/character/group/tag），
     * 没有这个标签（404）再退回 b-tree —— 先试带命名空间的键，再试裸名字。
     */
    private suspend fun namespacedIds(namespace: String, value: String, domain: String, language: String): List<Long> {
        if (namespace == "language") {
            return api.nozomiAll(HitomiEndpoints.indexNozomi(domain, value)).sorted()
        }
        val ids = try {
            if (namespace == "female" || namespace == "male") {
                api.nozomiAll(HitomiEndpoints.tagNozomi(domain, "$namespace:$value", language)).sorted()
            } else {
                // gallery 的 parodys 在站点上就是 series 路径
                val area = if (namespace == "parody") "series" else namespace
                api.nozomiAll(HitomiEndpoints.areaNozomi(domain, area, value, language)).sorted()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SourceException.NotFound) {
            emptyList()
        }
        if (ids.isNotEmpty()) return ids
        val version = api.version()
        val prefixed = lookup("$namespace:$value", domain, version).sorted()
        if (prefixed.isNotEmpty()) return prefixed
        return lookup(value, domain, version).sorted()
    }

    private suspend fun tagIds(term: String, domain: String, language: String): List<Long> = try {
        api.nozomiAll(HitomiEndpoints.tagNozomi(domain, term, language)).sorted()
    } catch (e: CancellationException) {
        throw e
    } catch (_: SourceException.NotFound) {
        // 标签 nozomi 不是每个都有
        emptyList()
    }

    /**
     * 文本搜索：空格分词、`-term` 排除、`namespace:value` 走命名空间索引；
     * 整个查询就是一条带命名空间的词时（如 `female:sole female`），把空格当作标签的一部分。
     * 多项取交集，结果按 id 降序（新→旧）。
     */
    suspend fun search(text: String, language: String): List<Long> {
        val terms = parseTerms(text)
        val effectiveLanguage = terms.language ?: language
        val domain = api.domain()
        var result: List<Long>? = null
        for (term in terms.positive) {
            val ids = idsForTerm(term, effectiveLanguage)
            val current = result
            result = if (current == null) ids else intersect(current, ids)
            if (result.isEmpty()) break
        }
        var acc = result ?: api.nozomiAll(HitomiEndpoints.indexNozomi(domain, effectiveLanguage)).sorted()
        for (term in terms.negative) {
            acc = subtract(acc, idsForTerm(term, effectiveLanguage))
            if (acc.isEmpty()) break
        }
        if (effectiveLanguage.isNotBlank() && effectiveLanguage != "all") {
            // nozomi 文件本身是新→旧；intersect 要求两边升序，这里必须排一次
            val languageIds = api.nozomiAll(HitomiEndpoints.indexNozomi(domain, effectiveLanguage)).sorted()
            acc = intersect(acc, languageIds)
        }
        return acc.sortedDescending()
    }

    /** b-tree 查找：从根节点一路往下，命中就取 data 段。 */
    internal suspend fun lookup(term: String, domain: String, version: String): List<Long> {
        val key = sha256Key(term)
        var address = 0L
        repeat(MAX_DEPTH) {
            val node = node(domain, version, address)
            if (node.keys.isEmpty()) return emptyList()
            var index = -1
            var exact = false
            for (i in node.keys.indices) {
                val cmp = compare(key, node.keys[i])
                if (cmp <= 0) {
                    index = i
                    exact = cmp == 0
                    break
                }
            }
            if (exact) {
                val range = node.dataRanges[index]
                return data(domain, version, range.first, range.last - range.first + 1)
            }
            if (node.isLeaf()) return emptyList()
            val childIndex = if (index < 0) node.keys.size else index
            val child = node.children.getOrNull(childIndex) ?: 0L
            if (child == 0L) return emptyList()
            address = child
        }
        throw SourceException.Parse("hitomi 索引层级超过 $MAX_DEPTH")
    }

    private suspend fun node(domain: String, version: String, address: Long): HitomiNode {
        val cacheKey = "$version@$address"
        nodeCache.get(cacheKey)?.let { return it }
        val url = HitomiEndpoints.indexFile(domain, version)
        val response = api.request(url, HitomiEndpoints.apiHeaders(), address..(address + NODE_SIZE - 1))
        val body = if (response.status == 206) {
            response.body
        } else {
            // 服务端忽略 Range 时整包回来，自己切一段
            slice(response.body, address, NODE_SIZE.toLong())
        }
        val node = parseNode(body)
        nodeCache.put(cacheKey, node)
        return node
    }

    private suspend fun data(domain: String, version: String, offset: Long, length: Long): List<Long> {
        if (offset < 0 || length <= 0 || length > MAX_DATA_BYTES) {
            throw SourceException.Parse("hitomi 索引数据段长度异常：$length")
        }
        val cacheKey = "$version@$offset-$length"
        dataCache.get(cacheKey)?.let { return it }
        val url = HitomiEndpoints.dataFile(domain, version)
        val response = api.request(url, HitomiEndpoints.apiHeaders(), offset until (offset + length))
        val body = if (response.status == 206) {
            response.body
        } else {
            slice(response.body, offset, length)
        }
        val ids = parseData(body)
        dataCache.put(cacheKey, ids)
        return ids
    }

    companion object {
        private const val NODE_SIZE = 464
        private const val BRANCH = 16
        private const val NODE_CACHE_SIZE = 256
        private const val DATA_CACHE_SIZE = 256
        private const val MAX_DEPTH = 64
        private const val MAX_KEYS = 4096
        private const val MAX_DATA_BYTES = 100_000_000L

        /** 少于这个数的纯名字结果视为残条，去 female/male 命名空间里补。 */
        internal const val PLAIN_TERM_FULL = 50

        fun sha256Key(term: String): ByteArray = term.lowercase().trim().encodeUtf8().sha256().toByteArray().copyOf(4)

        fun normalizeTerm(term: String): String = term.trim().lowercase().replace('_', ' ')

        /** 支持的命名空间；parody 在站点路径上叫 series（gallery 的 parodys 指向 /series/）。 */
        private val NAMESPACES =
            setOf("tag", "artist", "female", "male", "series", "parody", "character", "group", "language")

        /** `artist:fei` → (`artist`, `fei`)；不是命名空间语法返回 null。 */
        fun splitNamespace(term: String): Pair<String, String>? {
            val colon = term.indexOf(':')
            if (colon <= 0 || colon >= term.length - 1) return null
            val namespace = term.substring(0, colon).trim()
            if (namespace !in NAMESPACES) return null
            val value = term.substring(colon + 1).trim()
            if (value.isEmpty()) return null
            return namespace to value
        }

        fun parseTerms(text: String): HitomiTerms {
            val trimmed = text.trim().lowercase()
            val tokens = trimmed.split(Regex("""\s+""")).filter { it.isNotBlank() }
            val hasNegative = tokens.any { it.length > 1 && it.startsWith("-") }

            // 整条查询就是一条命名空间词时，空格属于标签本身：
            // `female:sole female`、`artist:fei`、`language:chinese`。
            if (!hasNegative && trimmed.count { it == ':' } == 1) {
                val namespace = trimmed.substringBefore(':').trim()
                val value = trimmed.substringAfter(':').trim().replace('_', ' ')
                if (namespace in NAMESPACES && value.isNotEmpty()) {
                    if (namespace == "language") {
                        val language = HitomiEndpoints.normalizeLanguage(value)
                        if (language != "all") {
                            return HitomiTerms(emptyList(), emptyList(), language)
                        }
                        // 不是合法语言码（如 "language:chinese big"），交给下面的空格分词
                    } else {
                        return HitomiTerms(positive = listOf("$namespace:$value"), negative = emptyList())
                    }
                }
            }

            val positive = mutableListOf<String>()
            val negative = mutableListOf<String>()
            var language: String? = null
            tokens.forEach { raw ->
                val term = raw.replace('_', ' ')
                when {
                    term.startsWith("language:") -> {
                        val value = term.substringAfter(':')
                        if (value.isNotBlank()) {
                            val normalized = HitomiEndpoints.normalizeLanguage(value)
                            if (normalized != "all") language = normalized
                        }
                    }
                    term.startsWith("-") && term.length > 1 -> negative += term.substring(1)
                    else -> positive += term
                }
            }
            return HitomiTerms(positive = positive, negative = negative, language = language)
        }

        fun parseNode(bytes: ByteArray): HitomiNode {
            val reader = BigEndianReader(bytes)
            val keyCount = reader.int()
            if (keyCount !in 0..MAX_KEYS) {
                throw SourceException.Parse("hitomi 索引节点 key 数量异常：$keyCount")
            }
            val keys = ArrayList<ByteArray>(keyCount)
            repeat(keyCount) {
                val keyLength = reader.int()
                if (keyLength !in 1..64) {
                    throw SourceException.Parse("hitomi 索引 key 长度异常：$keyLength")
                }
                keys.add(reader.bytes(keyLength))
            }
            val dataCount = reader.int()
            if (dataCount !in 0..MAX_KEYS) {
                throw SourceException.Parse("hitomi 索引 data 数量异常：$dataCount")
            }
            val ranges = ArrayList<LongRange>(dataCount)
            repeat(dataCount) {
                val offset = reader.uint64()
                val length = reader.int()
                ranges.add(offset until (offset + length))
            }
            val children = ArrayList<Long>(BRANCH + 1)
            repeat(BRANCH + 1) { children.add(reader.uint64()) }
            return HitomiNode(keys = keys, dataRanges = ranges, children = children)
        }

        fun parseData(bytes: ByteArray): List<Long> {
            if (bytes.size < 4) throw SourceException.Parse("hitomi 索引数据段太短：${bytes.size}")
            val reader = BigEndianReader(bytes)
            val count = reader.int()
            if (count <= 0 || count > 10_000_000) {
                throw SourceException.Parse("hitomi 索引 id 数量异常：$count")
            }
            if (bytes.size != count * 4 + 4) {
                throw SourceException.Parse("hitomi 索引数据段长度对不上：${bytes.size} != ${count * 4 + 4}")
            }
            val ids = ArrayList<Long>(count)
            repeat(count) { ids.add(reader.int().toLong() and 0xFFFFFFFFL) }
            return ids
        }

        private fun compare(a: ByteArray, b: ByteArray): Int {
            val top = minOf(a.size, b.size)
            for (i in 0 until top) {
                val x = a[i].toInt() and 0xFF
                val y = b[i].toInt() and 0xFF
                if (x != y) return x - y
            }
            return a.size - b.size
        }

        private fun intersect(a: List<Long>, b: List<Long>): List<Long> {
            val result = ArrayList<Long>(minOf(a.size, b.size))
            var i = 0
            var j = 0
            while (i < a.size && j < b.size) {
                val x = a[i]
                val y = b[j]
                when {
                    x < y -> i++
                    x > y -> j++
                    else -> {
                        result.add(x)
                        i++
                        j++
                    }
                }
            }
            return result
        }

        private fun subtract(a: List<Long>, b: List<Long>): List<Long> {
            val excluded = b.toHashSet()
            return a.filterNot { it in excluded }
        }

        private fun slice(bytes: ByteArray, offset: Long, length: Long): ByteArray {
            if (offset >= bytes.size) return ByteArray(0)
            val from = offset.toInt()
            val to = minOf(bytes.size.toLong(), offset + length).toInt()
            return bytes.copyOfRange(from, to)
        }
    }
}

/** 只读大端整数的小工具，越界就抛 Parse。 */
internal class BigEndianReader(private val bytes: ByteArray) {
    private var position = 0

    fun int(): Int {
        ensure(4)
        val value = ((bytes[position].toInt() and 0xFF) shl 24) or
            ((bytes[position + 1].toInt() and 0xFF) shl 16) or
            ((bytes[position + 2].toInt() and 0xFF) shl 8) or
            (bytes[position + 3].toInt() and 0xFF)
        position += 4
        return value
    }

    fun uint64(): Long {
        ensure(8)
        var value = 0L
        repeat(8) {
            value = (value shl 8) or (bytes[position + it].toLong() and 0xFF)
        }
        position += 8
        return value
    }

    fun bytes(count: Int): ByteArray {
        ensure(count)
        val result = bytes.copyOfRange(position, position + count)
        position += count
        return result
    }

    private fun ensure(count: Int) {
        if (count < 0 || position + count > bytes.size) {
            throw SourceException.Parse("hitomi 索引节点被截断：需要 $count 字节，剩 ${bytes.size - position}")
        }
    }
}
