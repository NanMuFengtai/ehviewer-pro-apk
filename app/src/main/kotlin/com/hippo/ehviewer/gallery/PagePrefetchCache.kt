package com.hippo.ehviewer.gallery

import com.hippo.ehviewer.image.Image
import java.util.concurrent.ConcurrentHashMap

/**
 * 下一话第一屏的预解码缓存（进程级，只存**第一屏**几张）。
 *
 * 为什么要它：切话会重建整个阅读器（`key(loader)`），新 loader 的页缓存是空的，
 * 第 1 页要从磁盘读 + 解码，切过去的头一两百毫秒是白屏/转圈。停在末屏时提前把下一话
 * 第一屏解好放这里，新 loader 的 `request(0)` 直接命中，不再走磁盘和解码。
 *
 * 生命周期：
 * - 放进来时由缓存持有 **一个 pin**（`Image` 是引用计数 + 回收，见 `Image.pin/unpin`）；
 * - `take` 取走时把这一份所有权交给 loader 的页缓存，之后由它 evict 时 unpin；
 * - 用户碰屏 / 离开末屏 / 退出阅读器 → 调 [discardScope]，把没被取走的图 unpin 掉。
 *
 * 只给「本地已下载的多话本」用：在线本预取会抢网络和带宽，既不该做也没意义。
 */
object PagePrefetchCache {
    private val entries = ConcurrentHashMap<String, Image>()

    /** 作用域：站点|作品|话。同一个 scope 里的 index 才是同一话的页。 */
    fun scopeKey(site: String, galleryId: String, chapter: String): String = "$site|$galleryId|$chapter"

    private fun key(scope: String, index: Int) = "$scope|$index"

    /** 已经预取过这一页吗（避免重复解码）。 */
    fun contains(scope: String, index: Int): Boolean = entries.containsKey(key(scope, index))

    /**
     * 放进缓存；同一个 key 已经有图时不覆盖（后来那张 unpin 丢掉），返回 false。
     */
    fun put(scope: String, index: Int, image: Image): Boolean {
        if (!image.pin()) return false
        val existing = entries.putIfAbsent(key(scope, index), image)
        if (existing != null) {
            // 已经有人预取过：把这次多出来的引用还回去
            image.unpin()
            return false
        }
        return true
    }

    /** 取走一页（所有权转给调用方）；没有返回 null。 */
    fun take(scope: String, index: Int): Image? = entries.remove(key(scope, index))

    /** 丢掉整个作用域里还没被取走的图（取消预取）。 */
    fun discardScope(scope: String) {
        val prefix = "$scope|"
        entries.keys.filter { it.startsWith(prefix) }.forEach { key ->
            entries.remove(key)?.unpin()
        }
    }

    fun clear() {
        entries.keys.toList().forEach { key ->
            entries.remove(key)?.unpin()
        }
    }

    /** 只给测试看：某个作用域里还留着几张。 */
    fun size(scope: String): Int {
        val prefix = "$scope|"
        return entries.keys.count { it.startsWith(prefix) }
    }
}
