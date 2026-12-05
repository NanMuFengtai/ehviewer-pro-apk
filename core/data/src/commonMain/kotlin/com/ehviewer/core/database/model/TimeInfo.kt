package com.ehviewer.core.database.model

import androidx.room.ColumnInfo

/**
 * 只有「哪个站的哪个画廊」+ 时间的表（收藏、历史）的公共父类。
 *
 * 主键在子类里声明成 (SITE, GID)；这里只负责字段，不声明 @Entity 注解。
 */
open class TimeInfo(
    @ColumnInfo(name = "SITE")
    var site: String,

    @ColumnInfo(name = "GID")
    var gid: Long,

    @ColumnInfo(name = "TIME")
    val time: Long,
)
