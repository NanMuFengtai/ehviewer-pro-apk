package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 收藏菜单（E 站 / nhentai）。
 *
 * 25 版起 Android 把「本地收藏」和「网络收藏夹」拆成两条互不影响的轴，iOS 照这个语义：
 * 本地收藏是这条记录本身，网络收藏夹是站点那边的槽位，两者可以同时为真。
 *
 * E 站现在是完整的 10 个夹：[networkSlot] 是当前所在夹（null 表示没在网络收藏里），
 * 点任意一行就是「加入/换夹」（站点那边再 addfav 一次即可，不用先移出），
 * 已收藏时多一行「移出网络收藏」。
 *
 * nhentai 的接口只有开关没有夹，所以 [categories] 为空时退回单行开关。
 *
 * 未登录时不给网络项，只在菜单里说明「只切换本地收藏」——iOS 没有 Toast，
 * 提示放在菜单里比一闪而过好读。
 */
@Composable
fun FavoriteMenu(
    localFavorited: Boolean,
    networkSupported: Boolean,
    networkLoggedIn: Boolean,
    networkSlot: Int?,
    categories: List<String> = emptyList(),
    networkBusy: Boolean = false,
    /** 网络收藏那一步失败的原因（失败不假装成功，原样显示在菜单里）。 */
    networkError: String? = null,
    onDismiss: () -> Unit,
    onToggleLocal: () -> Unit,
    onSelectNetworkCategory: (Int) -> Unit,
    onRemoveNetwork: () -> Unit,
    /** nhentai 那种没有夹、只有一个开关的站点用。 */
    onToggleNetwork: (() -> Unit)? = null,
) {
    val canPickCategory = networkSupported && networkLoggedIn && categories.isNotEmpty()
    val canToggleSingle = networkSupported && networkLoggedIn && categories.isEmpty() && onToggleNetwork != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("收藏") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MenuRow(
                    text = if (localFavorited) "本地收藏 ✓" else "本地收藏",
                    onClick = onToggleLocal,
                )
                if (networkSupported) {
                    when {
                        !networkLoggedIn -> {
                            MenuRow(text = "网络收藏夹（需登录）", enabled = false, onClick = {})
                            Hint("网络收藏夹需要登录，当前只切换本地收藏")
                        }

                        canPickCategory -> {
                            Text(
                                "网络收藏夹",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                            categories.forEachIndexed { index, name ->
                                MenuRow(
                                    text = if (networkSlot == index) "$name ✓" else name,
                                    enabled = !networkBusy,
                                    onClick = { onSelectNetworkCategory(index) },
                                )
                            }
                            if (networkSlot != null) {
                                MenuRow(
                                    text = "移出网络收藏",
                                    enabled = !networkBusy,
                                    onClick = onRemoveNetwork,
                                )
                            }
                        }

                        canToggleSingle -> {
                            val label = if (networkSlot != null) "移出网络收藏" else "加入网络收藏"
                            MenuRow(
                                text = if (networkBusy) "$label…" else label,
                                enabled = !networkBusy,
                                onClick = { onToggleNetwork?.invoke() },
                            )
                        }
                    }
                }
                // 网络那一步失败了要说清楚，不能只让行文案不动（用户会以为是点空了）
                if (networkError != null) {
                    Hint("网络收藏失败：$networkError")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun MenuRow(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    }
}
