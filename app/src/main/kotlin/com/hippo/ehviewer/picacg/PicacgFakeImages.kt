package com.hippo.ehviewer.picacg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * 内测假数据的**图片字节**（Android 侧）。
 *
 * 为什么和 core 的 [com.ehviewer.core.source.picacg.PicacgFake] 分开：
 * 那半边只拼 JSON（列表/详情/章节/页表）和判定 `fake-image:` 地址，两端共用；
 * 这半边要 `android.graphics`，iOS 用 UIKit 画一张等价的即可。
 *
 * 两边约定只靠一个东西：地址是 `fake-image:<path>`，path 就是画在图上的字
 * （封面是 id，正文页是 `p<话>-<页>`），截图里一眼能看出换没换。
 */
object PicacgFakeImages {

    /** 封面用的位图：一块底色 + 序号，截图里能看出换了一本。 */
    fun coverBitmap(seed: String): Bitmap {
        val width = 300
        val height = 420
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (abs(seed.hashCode()) % 360).toFloat()
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.85f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 52f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(seed.takeLast(8), width / 2f, height / 2f, paint)
        return bitmap
    }

    /** 正文页：一张带页码的 PNG，本地生成，不联网。 */
    fun pagePng(path: String): ByteArray {
        val width = 720
        val height = 1080
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (abs(path.hashCode()) % 360).toFloat()
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.25f, 0.72f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 96f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(path, width / 2f, height / 2f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }
}
