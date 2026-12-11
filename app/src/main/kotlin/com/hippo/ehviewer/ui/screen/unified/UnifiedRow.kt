package com.hippo.ehviewer.ui.screen.unified

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.ui.common.SourceBadge
import com.hippo.ehviewer.ui.destinations.GalleryDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HitomiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HtmangaDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.JmDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.screen.TokenArgs
import com.hippo.ehviewer.ui.screen.hitomi.HitomiDetailArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaDetailArgs
import com.hippo.ehviewer.ui.screen.jm.JmDetailArgs
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiDetailArgs
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 合并列表的通用行（规范 §2.3）：封面 56×76 + 标题（最多两行，行尾带源标记）+ 次行小字。
 *
 * 三个合并页（收藏 / 历史 / 下载）共用这一行，差别只在次行文案。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UnifiedRow(
    site: Int,
    title: String,
    subtitle: String,
    coverUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    progress: Float? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(76.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (!coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f).padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SourceBadge(site = site, modifier = Modifier.padding(start = 8.dp))
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 下载中的行给一条细进度，别让人只能靠「12/42」心算
            if (progress != null) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
fun UnifiedRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 84.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

/** 三个合并页共用的空态：一句人话，不用英文老梗。 */
@Composable
fun UnifiedEmpty(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 按源打开详情页。
 *
 * 合并页里每条都带 [site] 和原样 id，点错了就会拿非 E 站的 id 去走 E 站接口（必然 404），
 * 所以这里必须按站点分派，不能一律 `asDstWith`。
 */
fun DestinationsNavigator.openUnifiedDetail(
    site: Int,
    galleryId: String,
    gid: Long,
    token: String?,
) {
    when (site) {
        Sites.NHENTAI -> navigate(
            NhentaiDetailScreenDestination(NhentaiDetailArgs(galleryId.toLongOrNull() ?: gid)),
        )
        Sites.JM -> navigate(JmDetailScreenDestination(JmDetailArgs(galleryId.toLongOrNull() ?: gid)))
        Sites.PICACG -> navigate(PicacgDetailScreenDestination(galleryId))
        Sites.HITOMI -> navigate(HitomiDetailScreenDestination(HitomiDetailArgs(galleryId)))
        Sites.HTMANGA -> navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(galleryId)))
        else -> if (token != null) {
            navigate(GalleryDetailScreenDestination(TokenArgs(gid, token)))
        }
    }
}

/** 相对时间：刚看过 / N 分钟前 / 今天 / N 天前 / 日期。 */
fun humanTime(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val now = System.currentTimeMillis() / 1000
    val diff = (now - epochSeconds).coerceAtLeast(0)
    return when {
        diff < 60 -> "刚刚"
        diff < 3600 -> "${diff / 60} 分钟前"
        diff < 86400 -> "${diff / 3600} 小时前"
        diff < 86400 * 7 -> "${diff / 86400} 天前"
        else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date(epochSeconds * 1000))
    }
}
