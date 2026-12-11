package com.hippo.ehviewer.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 统一快捷操作条。
 *
 * 用户 2026-12-11 的要求：左滑快捷栏和「切换栏」取消每页一套，收藏/下载/分享/换源/详情
 * 在这一条里固定成同一组图标、同一个顺序，列表、详情、阅读器、下载页、历史页共用。
 *
 * 这个文件是那套约定的唯一来源：
 * - 顺序由 [QuickActionId] 枚举的声明顺序钉死，[QuickActionBar] 渲染前会再排一次，
 *   调用方传乱顺序也画不乱；
 * - 图标写在 sealed 分支里，调用方只能给文案和状态，改不了图标；
 * - 能力缺失时用 `enabled = false` 置灰，不把动作从列表里删掉（用户说过「没有对应能力时置灰而不是消失」）。
 *
 * 动效不在这里：条本身是静态的，出现/收起由承载它的页面决定（阅读器是 160ms 上滑 + 淡入，
 * 不用弹簧、不做回弹过冲）。
 */
enum class QuickActionId {
    FAVORITE,
    DOWNLOAD,
    SHARE,
    SWITCH_SOURCE,
    DETAIL,
}

/** 快速条上的一个动作。文案由调用方给（要过 `stringResource`），图标和 id 由类型固定。 */
@Immutable
sealed interface QuickAction {
    val id: QuickActionId
    val label: String
    val enabled: Boolean
    val selected: Boolean
    val icon: ImageVector

    @Immutable
    data class Favorite(
        override val label: String,
        override val selected: Boolean = false,
        override val enabled: Boolean = true,
    ) : QuickAction {
        override val id get() = QuickActionId.FAVORITE
        override val icon get() = if (selected) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder
    }

    @Immutable
    data class Download(
        override val label: String,
        override val enabled: Boolean = true,
    ) : QuickAction {
        override val id get() = QuickActionId.DOWNLOAD
        override val selected get() = false
        override val icon get() = Icons.Filled.Download
    }

    @Immutable
    data class Share(
        override val label: String,
        override val enabled: Boolean = true,
    ) : QuickAction {
        override val id get() = QuickActionId.SHARE
        override val selected get() = false
        override val icon get() = Icons.Filled.Share
    }

    @Immutable
    data class SwitchSource(
        override val label: String,
        override val enabled: Boolean = true,
    ) : QuickAction {
        override val id get() = QuickActionId.SWITCH_SOURCE
        override val selected get() = false
        override val icon get() = Icons.Filled.SwapHoriz
    }

    @Immutable
    data class Detail(
        override val label: String,
        override val enabled: Boolean = true,
    ) : QuickAction {
        override val id get() = QuickActionId.DETAIL
        override val selected get() = false
        override val icon get() = Icons.Filled.Info
    }
}

/** 五个动作的固定顺序：收藏 → 下载 → 分享 → 换源 → 详情。 */
val QuickActionOrder: List<QuickActionId> = QuickActionId.entries.toList()

/** 不管传进来的列表什么顺序，都按 [QuickActionOrder] 排好。 */
fun orderQuickActions(actions: List<QuickAction>): List<QuickAction> = actions.sortedBy { it.id.ordinal }

/**
 * 按固定顺序拼五条动作。
 *
 * 单独抽成纯函数（不碰 Compose）是为了单测能钉住「顺序不许改、置灰不许变成消失」，
 * 阅读器、列表、详情都调它，少一处手写就少一处漂移。
 */
fun buildQuickActions(
    favoriteLabel: String,
    downloadLabel: String,
    shareLabel: String,
    switchSourceLabel: String,
    detailLabel: String,
    favoriteSelected: Boolean = false,
    favoriteEnabled: Boolean = true,
    downloadEnabled: Boolean = true,
    shareEnabled: Boolean = true,
    switchSourceEnabled: Boolean = true,
    detailEnabled: Boolean = true,
): List<QuickAction> = listOf(
    QuickAction.Favorite(label = favoriteLabel, selected = favoriteSelected, enabled = favoriteEnabled),
    QuickAction.Download(label = downloadLabel, enabled = downloadEnabled),
    QuickAction.Share(label = shareLabel, enabled = shareEnabled),
    QuickAction.SwitchSource(label = switchSourceLabel, enabled = switchSourceEnabled),
    QuickAction.Detail(label = detailLabel, enabled = detailEnabled),
)

/**
 * 横向（默认）或纵向的一排动作。
 *
 * 外观：M3 `surfaceContainerHigh` 圆角胶囊 + 轻投影，不用白色半透明叠层；
 * 选中态用 primary 着色，置灰用 onSurface 38% 透明度。
 */
@Composable
fun QuickActionBar(
    actions: List<QuickAction>,
    onAction: (QuickAction) -> Unit,
    modifier: Modifier = Modifier,
    orientation: QuickActionOrientation = QuickActionOrientation.Horizontal,
) {
    val ordered = remember(actions) { orderQuickActions(actions) }
    Surface(
        modifier = modifier.testTag("quick-action-bar"),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 6.dp,
    ) {
        when (orientation) {
            QuickActionOrientation.Horizontal -> Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ordered.forEach { QuickActionItem(action = it, onAction = onAction) }
            }
            QuickActionOrientation.Vertical -> Column(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ordered.forEach { QuickActionItem(action = it, onAction = onAction) }
            }
        }
    }
}

enum class QuickActionOrientation { Horizontal, Vertical }

@Composable
private fun QuickActionItem(action: QuickAction, onAction: (QuickAction) -> Unit) {
    val contentColor = when {
        !action.enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
        action.selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = Modifier
            .testTag("quick-action-${action.id.name.lowercase()}")
            .width(58.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = action.enabled, role = Role.Button) { onAction(action) }
            .semantics {
                contentDescription = action.label
                if (action.selected) selected = true
            }
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = action.label,
            color = contentColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val DISABLED_ALPHA = 0.38f
