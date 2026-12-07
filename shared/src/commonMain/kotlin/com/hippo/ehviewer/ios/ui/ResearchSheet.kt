package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.search.QueryMapping
import com.ehviewer.core.source.search.ResearchSource
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.toResearchSource

/**
 * 站点 → 换源重搜里的源。禁漫不在映射表里，返回 null 表示「这站不参与换源」。
 * 和 [Site.toResearchSource] 互为反函数。
 */
fun ResearchSource.toSite(): Site = when (this) {
    ResearchSource.EH -> Site.EHENTAI
    ResearchSource.NHENTAI -> Site.NHENTAI
    ResearchSource.HITOMI -> Site.HITOMI
    ResearchSource.HTMANGA -> Site.HTMANGA
    ResearchSource.PICACG -> Site.PICACG
}

/**
 * 换源重搜的选择框。
 *
 * 只有一件事要保证：**映射失败时明说不支持，而不是切过去给一个空列表**。
 * 所以点了不支持的源（nhentai 的 `language:`、绅士漫画的 `-排除`）就地显示原因，
 * 不关框、不发请求；能搜但有降级（`female:x` → 裸关键词）时把提示交给列表页顶部横幅。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResearchSheet(
    query: String,
    originSite: Site,
    onDismiss: () -> Unit,
    /** 已经映射好可以直接搜：目标站点、真正要发出去的搜索词、降级提示（可能没有）。 */
    onSearch: (Site, String, String?) -> Unit,
) {
    val origin = originSite.toResearchSource()
    var message by remember(query, originSite) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("换源重搜") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "「$query」换个站再搜一次：",
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ResearchSource.entries.forEach { target ->
                        // 当前站自己也列出来：点了等于原地重搜（比如从详情标签进来时）
                        val selected = target == origin
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    val mapped = QueryMapping.map(query, target, origin)
                                    val unsupported = mapped.unsupported
                                    if (unsupported != null) {
                                        message = unsupported.message
                                    } else {
                                        onSearch(target.toSite(), mapped.text, mapped.notices.firstOrNull())
                                    }
                                },
                        ) {
                            Text(
                                text = "${target.label} · ${target.displayName}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) Color.White
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                message?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 换源后的降级提示条：贴在被切过去的那页顶部，点「知道了」收掉。
 * 为什么不是 Toast：iOS 没有 Android 的 Toast，而且这条提示要能一直读（可能不止一句）。
 */
@Composable
fun ResearchNoticeBar(text: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    }
}
