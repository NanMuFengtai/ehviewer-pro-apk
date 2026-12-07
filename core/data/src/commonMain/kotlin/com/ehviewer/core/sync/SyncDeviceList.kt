package com.ehviewer.core.sync

/**
 * 远端一台设备的概览。全部来自 PROPFIND，不下载日志内容。
 *
 * 为什么只信 `Last-Modified` 而不去读文件里的 op：`devices/` 下每台设备一个
 * `ops.jsonl`，本机那份可能上兆。为了在设置页列个清单就去把所有人的日志都拉一遍，
 * 代价太大；`contentLength + lastModified` 一次 PROPFIND 就全有了。
 */
data class SyncDeviceInfo(
    val deviceId: String,
    /** `ops.jsonl` 的字节数；null 表示目录在但没有日志文件（空目录，可安全删） */
    val opBytes: Long?,
    /** HTTP `Last-Modified` 原串，解析不了就是 null */
    val lastModified: String?,
    val isSelf: Boolean,
)

/** 设备在列表里的状态。 */
enum class SyncDeviceState {
    /** 本机：永远不可删 */
    SELF,

    /** 近期有写入 */
    ACTIVE,

    /** 超过阈值没有新写入，可以清理 */
    STALE,

    /** 服务器没给 `Last-Modified`（或者格式不认识）：不猜，标成未知、不提供删除 */
    UNKNOWN_AGE,
}

object SyncDeviceList {
    /** 超过这么多天没写入且不是本机，才允许清理。 */
    const val STALE_DAYS_DEFAULT = 30L

    private const val SHORT_ID_LENGTH = 8
    private const val DAY_MS = 86_400_000L

    /** 脱敏：UUID 只露前 8 位，足够区分又不至于把完整标识贴在界面上。 */
    fun shortId(deviceId: String): String = if (deviceId.length <= SHORT_ID_LENGTH) deviceId else deviceId.take(SHORT_ID_LENGTH) + "…"

    /**
     * 解析 HTTP `Last-Modified`。
     *
     * 只认 RFC 1123（`Sun, 06 Nov 1994 08:49:37 GMT`）和它的近亲
     * `06-Nov-1994 08:49:37 GMT`——这两条覆盖了 nginx / Nextcloud / 群晖 / 我们自己的测试服务。
     * 认不出来就返回 null，让上层显示「未知」，**不要**拿 0 或者当前时间冒充。
     */
    fun parseLastModified(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tokens = text.replace(",", " ").replace("-", " ").split(' ').filter { it.isNotEmpty() }
        if (tokens.size < 4) return null

        // 有可能带着星期前缀（Sun / Sunday），先找第一个纯数字当日期
        var index = 0
        while (index < tokens.size && tokens[index].toIntOrNull() == null) index++
        if (index + 1 >= tokens.size) return null

        val day = tokens[index].toIntOrNull() ?: return null
        val month = monthOf(tokens[index + 1]) ?: return null
        val yearRaw = tokens.getOrNull(index + 2)?.toIntOrNull() ?: return null
        // RFC 850 用两位年份：按「未来 50 年内」解释（RFC 7231 的建议），
        // 94 是 1994 而不是 2094——我们自己的测试服务就给这种格式
        val year = when {
            yearRaw >= 100 -> yearRaw
            yearRaw >= 70 -> 1900 + yearRaw
            else -> 2000 + yearRaw
        }

        val timeText = tokens.getOrNull(index + 3) ?: return null
        val pieces = timeText.split(':')
        if (pieces.size < 3) return null
        val hour = pieces[0].toIntOrNull() ?: return null
        val minute = pieces[1].toIntOrNull() ?: return null
        val second = pieces[2].toIntOrNull() ?: return null
        if (day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..60) return null

        return (daysFromCivil(year, month, day) * 86_400L + hour * 3_600L + minute * 60L + second) * 1_000L
    }

    /** 最后写入时间：解析不出来就是 null。 */
    fun lastSeenAt(info: SyncDeviceInfo, nowMs: Long): Long? = parseLastModified(info.lastModified)?.takeIf { it in 0..(nowMs + DAY_MS) }

    /** 距上次写入多少天；没有时间就是 null。 */
    fun ageDays(info: SyncDeviceInfo, nowMs: Long): Long? = lastSeenAt(info, nowMs)?.let { (nowMs - it) / DAY_MS }

    fun stateOf(
        info: SyncDeviceInfo,
        nowMs: Long,
        staleDays: Long = STALE_DAYS_DEFAULT,
    ): SyncDeviceState {
        if (info.isSelf) return SyncDeviceState.SELF
        val age = ageDays(info, nowMs) ?: return SyncDeviceState.UNKNOWN_AGE
        return if (age >= staleDays) SyncDeviceState.STALE else SyncDeviceState.ACTIVE
    }

    /**
     * 能不能删。三个条件都必须满足：不是本机、有明确时间、超期。
     *
     * 「时间未知」一律不给删：删一台不知道多久没用过的设备，等于赌它再也不回来。
     */
    fun canDelete(
        info: SyncDeviceInfo,
        nowMs: Long,
        staleDays: Long = STALE_DAYS_DEFAULT,
    ): Boolean = stateOf(info, nowMs, staleDays) == SyncDeviceState.STALE

    /** 本机排最前，其余按最后写入时间从新到旧；时间未知的排最后。 */
    fun sortForDisplay(devices: List<SyncDeviceInfo>, nowMs: Long): List<SyncDeviceInfo> = devices.sortedWith(
        compareByDescending<SyncDeviceInfo> { it.isSelf }
            .thenByDescending { lastSeenAt(it, nowMs) ?: Long.MIN_VALUE }
            .thenBy { it.deviceId },
    )

    /** `devices/<id>/ops.jsonl` —— 删除时先删它。 */
    fun opsPath(root: String, deviceId: String): String = root.trim('/') + "/devices/" + deviceId + "/ops.jsonl"

    /** `devices/<id>` —— 日志没了以后连空目录一起收掉。 */
    fun dirPath(root: String, deviceId: String): String = root.trim('/') + "/devices/" + deviceId

    private fun monthOf(name: String): Int? = when (name.lowercase()) {
        "jan" -> 1
        "feb" -> 2
        "mar" -> 3
        "apr" -> 4
        "may" -> 5
        "jun" -> 6
        "jul" -> 7
        "aug" -> 8
        "sep" -> 9
        "oct" -> 10
        "nov" -> 11
        "dec" -> 12
        else -> null
    }

    /**
     * 公历日期 → 1970-01-01 起的天数（Howard Hinnant 的 days_from_civil）。
     *
     * 不引 datetime 库：commonMain 里没有，而这里只需要一个不涉时区的换算。
     */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = year - if (month <= 2) 1 else 0
        val era = (if (y >= 0) y else y - 399) / 400
        val yearOfEra = y - era * 400
        val dayOfYear = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era.toLong() * 146_097L + dayOfEra.toLong() - 719_468L
    }
}
