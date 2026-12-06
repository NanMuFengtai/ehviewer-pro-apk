package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException

/**
 * picacg 的 id 与数据库主键之间的换算。
 *
 * 哔咔的 `comic.id` 是 Mongo ObjectId：**24 位十六进制**（如 `5f7a1b2c3d4e5f6a7b8c9d0e`），
 * 装不进 `Long`。而所有业务表的主键都是 `(SITE, GID: Long)`，改主键类型代价太大，
 * 所以：**取前 15 位十六进制（60 bit）当 `GID`**，完整 id 另存 `GID_TEXT`。
 *
 * - 60 bit 落在正数区间（`2^60 - 1 < 2^63`），不会出现负数主键；
 * - 碰撞概率 2^-60：同一站内两本不同书撞号的概率约等于不存在，真要撞了 `GID_TEXT` 也能分辨；
 * - **`GID_TEXT` 是事实来源**：下载页跳详情、发请求都用它，`GID` 只用来做键。
 *
 * 非法 id 直接抛 [SourceException.Parse]：宁可让下载任务失败并给出原因，
 * 也不要悄悄把 `0` 当 gid 写进表里（那种行会跟别人的下载打架）。
 */
object PicacgId {

    /** 取前多少位十六进制当 Long。15 位 = 60 bit。 */
    const val GID_HEX_LENGTH = 15

    /** ObjectId 的完整长度：24 位十六进制。 */
    const val FULL_HEX_LENGTH = 24

    private const val HEX = "0123456789abcdef"

    fun isValid(galleryId: String): Boolean {
        val id = galleryId.trim().lowercase()
        return id.length == FULL_HEX_LENGTH && id.all { it in HEX }
    }

    /**
     * 24 位十六进制 → 60 bit 的 `Long`。
     *
     * 大小写不敏感（先 lowercase 再取）；长度不对或含非十六进制字符抛 [SourceException.Parse]。
     */
    fun toLongGid(galleryId: String): Long {
        val id = galleryId.trim().lowercase()
        if (id.length != FULL_HEX_LENGTH) {
            throw SourceException.Parse("picacg id 应该是 24 位十六进制，实际 ${id.length} 位：${galleryId.take(FULL_HEX_LENGTH)}")
        }
        if (!id.all { it in HEX }) {
            throw SourceException.Parse("picacg id 里有非十六进制字符：${galleryId.take(FULL_HEX_LENGTH)}")
        }
        return id.substring(0, GID_HEX_LENGTH).toLong(16)
    }

    /** 数据库里的 `GID` 换回「能显示的前缀」；完整 id 请读 `GID_TEXT`，这里只是兜底。 */
    fun prefixOf(longGid: Long): String = longGid.toString(16).padStart(GID_HEX_LENGTH, '0')
}
