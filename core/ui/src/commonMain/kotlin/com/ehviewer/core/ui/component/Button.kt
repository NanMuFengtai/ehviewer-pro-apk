package com.ehviewer.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 注意：这里不用 Material3 1.9 的 `FilledIconButton(shapes = ...)`。
 *
 * 实测（180320，E 站详情）带 `IconButtonShapes` 的 Filled/Tonal IconButton 在语义树里有
 * 126×126 的 bounds，但点中心/四角都不触发 onClick，logcat 一条日志都没有；同一排的
 * 普通 FilledTonalButton（下载/阅读）正常。换回标准 IconButton + 背景形状后点击恢复。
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
) = IconToggleButton(
    checked = checked,
    onCheckedChange = onCheckedChange,
    modifier = modifier
        .background(if (checked) colors.checkedContainerColor else colors.containerColor, CircleShape)
        .size(40.dp),
    enabled = enabled,
    colors = colors,
    interactionSource = interactionSource,
    content = content,
)
