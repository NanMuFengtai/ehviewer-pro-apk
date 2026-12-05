package com.ehviewer.core.export

/**
 * 导出文件名规则。
 *
 * 全部是纯函数：批量导出最烦的就是「名字冲突」和「非法字符」，这些必须能单测，
 * 不能等到 SAF 那边写失败才发现。
 */
object ExportNaming {
    /** 太长的名字在 SAF 上会被截断甚至创建失败，120 是各文件系统的安全线。 */
    const val MAX_LENGTH: Int = 120

    /** Windows 保留名：即使 Android 上没事，导到 PC 上解压就炸，顺手挡掉。 */
    private val RESERVED = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    private val ILLEGAL = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /**
     * 文件名主体：`<标题> [<gid>]`。
     *
     * 带 gid 是为了「标题被改过」或「两个站同名作品」时还能对上库里的记录。
     */
    fun baseName(title: String?, gid: Long): String {
        val cleaned = sanitize(title.orEmpty()).ifEmpty { "gallery" }
        val suffix = " [$gid]"
        val room = MAX_LENGTH - suffix.length
        val clipped = if (cleaned.length > room) cleaned.take(room).trimEnd() else cleaned
        return clipped + suffix
    }

    fun fileName(title: String?, gid: Long, extension: String = "cbz"): String = baseName(title, gid) + "." + extension.trimStart('.')

    /** 去掉非法字符、控制字符、结尾的点和空格（Windows 上尾部点会被吃掉）。 */
    fun sanitize(raw: String): String {
        val builder = StringBuilder(raw.length)
        raw.forEach { ch ->
            when {
                ch in ILLEGAL -> builder.append('_')
                ch.code < 0x20 -> Unit
                else -> builder.append(ch)
            }
        }
        var result = builder.toString().trim().trimEnd('.', ' ')
        // 连续空白压成一个空格，别让标题里的换行把名字撑长
        result = result.replace(Regex("\\s+"), " ")
        if (result.isEmpty()) return ""
        val stem = result.substringBefore('.')
        if (stem.uppercase() in RESERVED) result = "_$result"
        return result
    }

    fun withCounter(name: String, counter: Int): String {
        if (counter <= 1) return name
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            name.substring(0, dot) + " ($counter)" + name.substring(dot)
        } else {
            "$name ($counter)"
        }
    }

    /**
     * 解决同名冲突。
     *
     * @param existing 目标目录里已经有的文件名（小写比较，Android 上大小写不敏感但 FAT 上敏感）
     * @return 最终要用的文件名；[ConflictPolicy.SKIP] 且已存在时返回 null
     */
    fun resolve(existing: Set<String>, desired: String, policy: ConflictPolicy): String? {
        val taken = existing.mapTo(HashSet()) { it.lowercase() }
        if (desired.lowercase() !in taken) return desired
        return when (policy) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> desired
            ConflictPolicy.RENAME -> {
                var counter = 2
                while (counter <= 1000) {
                    val candidate = withCounter(desired, counter)
                    if (candidate.lowercase() !in taken) return candidate
                    counter++
                }
                // 目录里塞了几千个同名文件才会走到这里，认输
                null
            }
        }
    }
}

enum class ConflictPolicy {
    /** 已有同名文件就跳过这本 */
    SKIP,

    /** 覆盖同名文件 */
    OVERWRITE,

    /** 自动加 (2)(3) */
    RENAME,
    ;

    companion object {
        fun fromValue(value: Int) = entries.getOrElse(value) { RENAME }
    }
}
