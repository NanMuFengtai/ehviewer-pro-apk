package com.hippo.ehviewer.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.collectAsState

/**
 * 内容页顶部的源标签条（六个源横排，可左右滑）。
 *
 * 取代抽屉里那个折叠胶囊：胶囊是「开抽屉 → 点开 → 选源」三步，还夹着抽屉的开合动画，
 * 用户反馈不顺滑。常驻标签条一步到位，当前源一眼可见，标签自己会跟到可见区域。
 *
 * 只做底色与文字的 [animateColorAsState] 渐变（140ms），不做交叉淡化、不加涟漪，
 * 切源时内容直接换，不出现半透明叠层。
 */
@Composable
fun SourceTabStrip(
    modifier: Modifier = Modifier,
    onSelect: ((Int) -> Unit)? = null,
    current: Int? = null,
    sourceKeys: IntArray? = null,
) {
    // 连页模式下以 pager 当前页为准；没有 pager（非连页的页面）才退回设置里的源
    val pager = LocalSourcePager.current
    val site by Settings.contentSource.collectAsState()
    val active = current ?: pager?.currentSite ?: site
    // 顺序必须跟 pager 的页序一致：标签上从左到右就是手指滑动的顺序。
    // 之前这里固定用 Sites.all（E/N/禁/漫/绅士/哔），pager 却是 E/N/H/绅士/哔/禁，
    // 于是「点禁漫」和「滑到禁漫」落在不同页、从绅士往左滑会跳站（用户 12-12 下午报的）。
    val keys = sourceKeys ?: if (pager != null) SOURCE_PAGER_ORDER else Sites.all
    val listState = rememberLazyListState()
    val index = keys.indexOf(active).coerceAtLeast(0)
    LaunchedEffect(active) {
        // 留一个前项做上下文，别让选中的贴在最左边
        runCatching { listState.animateScrollToItem((index - 1).coerceAtLeast(0)) }
    }
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(keys.size) { i ->
            val key = keys[i]
            SourceTab(
                label = sourceLabelOf(key),
                accent = SiteAccent.of(key),
                selected = key == active,
                onClick = {
                    if (key != active) {
                        // 有 pager 就滑过去；没有才退回写设置换源
                        when {
                            pager != null -> pager.switchTo(key)
                            onSelect != null -> onSelect(key)
                            else -> switchContentSource(key)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SourceTab(
    label: String,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = tween(140),
        label = "sourceTabBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(140),
        label = "sourceTabText",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.45f) else Color.Transparent,
        animationSpec = tween(140),
        label = "sourceTabBorder",
    )
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(container)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(
            modifier = Modifier
                .size(if (selected) 7.dp else 5.dp)
                .background(accent, CircleShape),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
        )
    }
}

/** 源名（和抽屉胶囊、源标记用同一套，别各写一份）。 */
internal fun sourceLabelOf(site: Int): String = when (site) {
    Sites.NHENTAI -> "nhentai"
    Sites.HITOMI -> "hitomi"
    Sites.HTMANGA -> "绅士漫画"
    Sites.JM -> "禁漫"
    Sites.PICACG -> "哔咔"
    else -> "E-Hentai"
}

/**
 * 切源：只写 [Settings.contentSource]。
 *
 * MainActivity 里 NavHost 的 start 由它算出来，值一变整张图按新源重建并落到该源的默认内容页，
 * 不需要再 navigate 一次（多调一次会和重建抢，落点反而不定）。
 */
internal fun switchContentSource(target: Int) {
    if (Settings.contentSource.value == target) return
    Settings.contentSource.value = target
}
