package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.reader.AutoPageController

/** 阅读器底栏：页码 / 滑块 / 自动翻页 / 设置。可隐藏，点中间区域切换。 */
@Composable
fun ReaderBottomBar(
    page: Int,
    total: Int,
    onSeek: (Int) -> Unit,
    autoPlaying: Boolean,
    autoSupported: Boolean,
    onToggleAuto: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color(0xFF1C1C1C).copy(alpha = 0.94f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "${page + 1}/$total",
                color = Color(0xFFDDDDDD),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(64.dp),
            )
            if (total > 1) {
                Slider(
                    value = (page + 1).toFloat(),
                    onValueChange = { onSeek(it.toInt().coerceIn(1, total) - 1) },
                    valueRange = 1f..total.toFloat(),
                    modifier = Modifier.weight(1f),
                )
            } else {
                Box(modifier = Modifier.weight(1f))
            }
            IconButton(onClick = onToggleAuto, enabled = autoSupported) {
                Icon(
                    imageVector = if (autoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (autoPlaying) "暂停自动翻页" else "自动翻页",
                    tint = if (autoSupported) Color(0xFFDDDDDD) else Color(0xFF666666),
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "阅读设置",
                    tint = Color(0xFFDDDDDD),
                )
            }
        }
    }
}

/** 阅读设置弹窗：本批新增的开关都在这里。 */
@Composable
fun ReaderSettingsDialog(
    horizontal: Boolean,
    onHorizontal: (Boolean) -> Unit,
    twoPage: Boolean,
    onTwoPage: (Boolean) -> Unit,
    twoPageReversed: Boolean,
    onTwoPageReversed: (Boolean) -> Unit,
    autoPage: Boolean,
    onAutoPage: (Boolean) -> Unit,
    autoInterval: Int,
    onAutoInterval: (Int) -> Unit,
    autoLoop: Boolean,
    onAutoLoop: (Boolean) -> Unit,
    brightness: Boolean,
    onBrightness: (Boolean) -> Unit,
    brightnessValue: Float,
    onBrightnessValue: (Float) -> Unit,
    tapPreset: TapPreset,
    onTapPreset: (TapPreset) -> Unit,
    tapInvert: TapInvert,
    onTapInvert: (TapInvert) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text("阅读设置") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SwitchRow("横向翻页", horizontal, onToggle = onHorizontal)
                SwitchRow("双页（仅横向）", twoPage && horizontal, enabled = horizontal, onToggle = onTwoPage)
                if (twoPage && horizontal) {
                    SwitchRow("双页反向（从右往左）", twoPageReversed, onToggle = onTwoPageReversed)
                }
                SwitchRow("自动翻页", autoPage, onToggle = onAutoPage)
                if (autoPage) {
                    Text(
                        "间隔：$autoInterval 秒",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = autoInterval.toFloat(),
                        onValueChange = { onAutoInterval(it.toInt()) },
                        valueRange = AutoPageController.MIN_INTERVAL_MS.toFloat() / 1000f..
                            AutoPageController.MAX_INTERVAL_SECONDS.toFloat(),
                        steps = 0,
                    )
                    SwitchRow("到末尾后循环", autoLoop, onToggle = onAutoLoop)
                }
                SwitchRow("自定义亮度", brightness, onToggle = onBrightness)
                if (brightness) {
                    Slider(
                        value = brightnessValue,
                        onValueChange = onBrightnessValue,
                        valueRange = 0.1f..1f,
                    )
                }
                Text(
                    "点按区域：${tapPreset.label()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TapPreset.entries.forEach { preset ->
                        TextButton(
                            onClick = { onTapPreset(preset) },
                            enabled = preset != tapPreset,
                        ) { Text(preset.label(), style = MaterialTheme.typography.labelSmall) }
                    }
                }
                Text(
                    "点按反向：${tapInvert.label()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TapInvert.entries.forEach { mode ->
                        TextButton(
                            onClick = { onTapInvert(mode) },
                            enabled = mode != tapInvert,
                        ) { Text(mode.label(), style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        },
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onToggle, enabled = enabled)
    }
}
