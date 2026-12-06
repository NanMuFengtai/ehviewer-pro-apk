package com.ehviewer.core.source

/**
 * 内容源标识。
 *
 * 只用于 core 内部与 UI 的弱引用；Android 侧 `Sites` 的整数常量仍保留，
 * 接入时做一次映射，不要把 app 的整数枚举漏进 core。
 */
enum class SourceId(val key: String) {
    EH("eh"),
    NHENTAI("nhentai"),
    HITOMI("hitomi"),
    JM("jm"),
    PICACG("picacg"),
    HTMANGA("htmanga"),
}
