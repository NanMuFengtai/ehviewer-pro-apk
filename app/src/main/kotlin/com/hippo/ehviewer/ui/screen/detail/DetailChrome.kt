package com.hippo.ehviewer.ui.screen.detail

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 六个详情页共用的顶栏。
 *
 * 为什么要有这个：详情页以前各写一套，hitomi / htmanga 干脆没有顶栏，
 * 内容直接顶到状态栏和挖孔下面（用户原话：「文字顶到最上面格子上了」）。
 * 统一成 [TopAppBar] 以后，状态栏 inset 由 Material3 的默认 `windowInsets` 处理，
 * 返回键也固定是左上角这一个。
 *
 * E 站详情用的是 `MediumFlexibleTopAppBar`（大标题会随滚动收起），那是 E 站原来的观感，
 * 作为基准保留；其余五页用这一个，保证「顶栏高度、标题字号、返回键位置」一致。
 */
@Composable
fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.AutoMirrored.Default.ArrowBack, contentDescription = null)
            }
        },
        actions = actions,
    )
}

/**
 * 详情页正文的统一口径（以 E 站详情为基准）。
 *
 * 六个页面原来各写各的：封面 140 / 116 / 自适应、左右留白 12 / 16、标题到封面的间距 8 / 12 / 16。
 * 这里只钉住四个数，改的时候只改这一处，别再各页调各自的魔数。
 */
object DetailStyle {
    /** 左右留白。 */
    val horizontal = 16.dp

    /** 顶栏下面第一块内容的上留白（顶栏自己已经带状态栏 inset）。 */
    val top = 8.dp

    /** 封面宽度：116dp 是 E 站详情在用、hitomi / jm 也已经是这个值。 */
    val coverWidth = 116.dp

    /** 封面与右侧标题列的间距。 */
    val coverGap = 14.dp

    /** 正文/标签区每块之间的竖向间距。 */
    val blockGap = 10.dp

    /** 列表底部留白，避免最后一行被导航条压住。 */
    val bottom = 24.dp
}

/** 详情页正文的统一内边距。 */
val DetailContentPadding = androidx.compose.foundation.layout.PaddingValues(
    start = DetailStyle.horizontal,
    end = DetailStyle.horizontal,
    top = DetailStyle.top,
    bottom = DetailStyle.bottom,
)

/** 顶栏下面的整页容器统一上留白，用于不是 LazyColumn 的页面（htmanga 的 verticalScroll）。 */
fun Modifier.detailContentPadding(): Modifier = padding(
    start = DetailStyle.horizontal,
    end = DetailStyle.horizontal,
    top = DetailStyle.top,
    bottom = DetailStyle.bottom,
)
