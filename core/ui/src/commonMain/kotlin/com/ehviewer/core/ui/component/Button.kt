package com.ehviewer.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 注意：这里不用 Material3 1.9 的 `FilledIconButton(shapes = ...)` 和 `IconToggleButton`。
 *
 * 实测（180320/180331，E 站详情）：
 * - 带 `IconButtonShapes` 的 Filled/Tonal IconButton 在语义树里有 126×126 的 bounds，
 *   点中心/四角都不触发 onClick，logcat 一条日志都没有；同一排的普通 FilledTonalButton
 *   （下载/阅读）正常。
 * - 收藏那个 `IconToggleButton` 换成标准 `IconButton` 后点击立刻恢复（`QA_FAV_TAP pressed`），
 *   而换成 `IconButton` 之前连日志都没有。所以坏的是 `IconToggleButton` 这条分支，不只是 shapes。
 *
 * 结论：两个包装都用标准 `IconButton` + 手动背景圆，`checked` 自己翻成 onClick。
 * `shapes` 参数保留只为调用点不改签名，内部忽略。
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun FilledTertiaryIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shapes: IconButtonShapes = IconButtonDefaults.shapes(),
    colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit,
) = IconButton(
    onClick = onClick,
    modifier = modifier
        .background(colors.containerColor, CircleShape)
        .size(40.dp),
    enabled = enabled,
    colors = colors,
    interactionSource = interactionSource,
    content = content,
)

@Composable
@Suppress("UNUSED_PARAMETER")
fun FilledTertiaryIconToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shapes: IconToggleButtonShapes = IconButtonDefaults.toggleableShapes(),
    colors: IconToggleButtonColors = IconButtonDefaults.filledTonalIconToggleButtonColors(
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    ),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit,
) {
    // 只取选中/未选中的容器与内容色；禁用态交给 iconButtonColors 从这两个色自动推。
    val iconButtonColors = IconButtonDefaults.iconButtonColors(
        containerColor = if (checked) colors.checkedContainerColor else colors.containerColor,
        contentColor = if (checked) colors.checkedContentColor else colors.contentColor,
    )
    IconButton(
        onClick = { onCheckedChange(!checked) },
        modifier = modifier
            .background(iconButtonColors.containerColor, CircleShape)
            .size(40.dp),
        enabled = enabled,
        colors = iconButtonColors,
        interactionSource = interactionSource,
        content = content,
    )
}
