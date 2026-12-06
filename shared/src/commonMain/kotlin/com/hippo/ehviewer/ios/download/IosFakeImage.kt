package com.hippo.ehviewer.ios.download

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * picacg 假数据的图片字节（iOS 侧）。
 *
 * core 的 `PicacgFake` 只给 JSON 和 `fake-image:` 地址约定，图片字节按设计留给各端生成：
 * Android 用 `PicacgFakeImages`（`android.graphics`）现画，iOS 不引 UIKit 是为了让这段代码
 * 留在 commonMain、单测也能跑——这里内嵌一张 96×96 的 PNG（362 字节），所有假页共用。
 *
 * 为什么不做「按页画页码」：那要 UIKit 渲染 + PNG 编码，收益只是截图里能看到页码，
 * 而页码阅读器底栏本来就有。冒烟要证明的是「页表→下载→能显示」，同一张图足够。
 */
@OptIn(ExperimentalEncodingApi::class)
object IosFakeImage {

    /** 96×96 纯色 + 对角亮带，一眼能看出是图不是空白。 */
    private const val PNG_B64: String =
        "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAIAAABt+uBvAAABMUlEQVR42u3bwQ3CMBREwe2IkrhTEidKoiQ6WEvEiZJ4pBSwmhPI/+X5/g6/x+tz2He2PaHT94RO3xM6fU/o9D2h0/eETt8TOn1P6PQ9odP3hE5fEjoDIDpnAbrov+LQ6XtCp+8Jnb4ndPqe0Ol7QqfvCZ2+J3T6ntAZvGrQOQjoru9robM70L3fZkNnR6AV3vVDZxegdW5CQmcy0Gr3RKEzDWjNW7TQmQC08h1j6GwCcgMbOn8C0WlAdBoQnQZEpwHRaUB0GhCdBkRnUw6lF6OjF9OL6cX0YnoxvZheTC9GRy+mF9OL6cX0YnoxvZhejI5eTC+mF9OL6cX0YnoxvZhejI5eTC+mF9OL6cX0YnoxvRgdvZheTC+mF9OL6cX0YnoxOnoxvZheTC+mF7vCL4wfI+gW4LnxhugAAAAASUVORK5CYII="

    private val bytes: ByteArray by lazy { Base64.decode(PNG_B64) }

    /** 假页/假封面的字节。参数只用于日志/调试，内容不随它变。 */
    @Suppress("UNUSED_PARAMETER")
    fun png(path: String): ByteArray = bytes
}
