package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
 * 和 Android 的差异（当前）：
 * - Android 菜单里是 10 个网络夹（0–9），iOS 这边 [com.hippo.ehviewer.ios.source.EhSource] 还只有
 *   「加入默认夹」一个动作（没有 favcat 参数、也没有移出接口），所以只给一个网络夹开关，
 *   而且 E 站加进去之后不能在这里撤（nhentai 可以）。这条写进 docs/IOS-FAVORITES.md。
 * - 未登录时不给网络项，只在菜单里说明「只切换本地收藏」——iOS 没有 Toast，
 *   提示放在菜单里比一闪而过好读。
 */
@Composable
fun FavoriteMenu(
    localFavorited: Boolean,
    networkSupported: Boolean,
    networkLoggedIn: Boolean,
    networkFavorited: Boolean,
    networkRemovable: Boolean,
    onDismiss: () -> Unit,
    onToggleLocal: () -> Unit,
    onToggleNetwork: () -> Unit,
) {
    val networkEnabled = networkSupported && networkLoggedIn &&
        (!networkFavorited || networkRemovable)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("收藏") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                MenuRow(
                    text = if (localFavorited) "本地收藏 ✓" else "本地收藏",
                    onClick = onToggleLocal,
                )
                if (networkSupported) {
                    val label = when {
                        !networkLoggedIn -> "网络收藏夹（需登录）"
                        networkFavorited && !networkRemovable -> "已加入网络收藏"
                        networkFavorited -> "移出网络收藏"
                        else -> "加入网络收藏（默认夹）"
                    }
                    MenuRow(
                        text = label,
                        enabled = networkEnabled,
                        onClick = onToggleNetwork,
                    )
                    if (!networkLoggedIn) {
                        Text(
                            "网络收藏夹需要登录，当前只切换本地收藏",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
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
