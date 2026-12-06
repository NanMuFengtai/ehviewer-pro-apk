package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.installedSourceIds
import com.hippo.ehviewer.ios.source.refreshPlatformSources
import com.hippo.ehviewer.ios.store.Account
import com.hippo.ehviewer.ios.store.HistoryStore
import com.hippo.ehviewer.ios.store.Prefs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenHistory: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionTitle("账号")
            SettingRow("登录 / 切换账号") { onOpenLogin() }
            SmallLine(
                "E站 " + (if (Account.isEhLoggedIn()) "已登录" else "未登录") +
                    " · N站 " + (if (Account.isNhentaiLoggedIn()) "已登录" else "未登录") +
                    " · 禁漫 " + (if (Account.isJmLoggedIn()) "已登录" else "未登录"),
            )

            HorizontalDivider()

            SectionTitle("浏览")
            SettingRow("阅读记录") { onOpenHistory() }
            SettingRow("清空阅读记录") { HistoryStore.clear() }

            HorizontalDivider()

            SectionTitle("hitomi")
            HitomiSettings()
            SmallLine("iOS 没有系统代理设置，要走 VPN/代理 App 放行 hitomi.la 与资源域名。")

            HorizontalDivider()

            SectionTitle("绅士漫画")
            HtmangaSettings()

            HorizontalDivider()

            SectionTitle("阅读器")
            var horizontal by remember { mutableStateOf(Prefs.getString("reader.horizontal") == "1") }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("横向翻页", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = horizontal,
                    onCheckedChange = {
                        horizontal = it
                        Prefs.putString("reader.horizontal", if (it) "1" else "0")
                    },
                )
            }

            HorizontalDivider()

            SectionTitle("外观")
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("深色模式", style = MaterialTheme.typography.bodyLarge)
                Switch(checked = darkTheme, onCheckedChange = onDarkThemeChange)
            }

            HorizontalDivider()

            SectionTitle("关于")
            SmallLine("很太之家 iOS 版")
            SmallLine("1.15.28")
            SmallLine("内容来源：E-Hentai / nhentai / 禁漫")
        }
    }
}

@Composable
private fun HitomiSettings() {
    val wired = remember { installedSourceIds().contains(SourceId.HITOMI.key) }
    var language by remember { mutableStateOf(Prefs.getString("hitomi.language") ?: "all") }
    var domain by remember { mutableStateOf(Prefs.getString("hitomi.domain") ?: "") }

    SmallLine(if (wired) "状态：已接入 core 源" else "状态：core 侧 hitomi 实现还没合入（传输层和界面已就位）")

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            "all" to "全部",
            "chinese" to "中文",
            "english" to "英文",
            "japanese" to "日文",
        ).forEach { (key, label) ->
            val selected = language == key
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    )
                    .clickable {
                        language = key
                        Prefs.putString("hitomi.language", key)
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = domain,
            onValueChange = { domain = it },
            label = { Text("资源域名（兜底）") },
            placeholder = { Text("gold-usergeneratedcontent.net") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                Prefs.putString("hitomi.domain", domain.trim())
                // 兜底域名是构造 HitomiSource 时传进去的，改完要重建一次才生效
                refreshPlatformSources()
            },
        ) { Text("保存") }
    }
    SmallLine("域名会轮换（以前是 hitomi.la，现在是 gold-usergeneratedcontent.net）。自动发现失败时用这里手填。")
}

/**
 * 绅士漫画（wnacg）设置：只放域名。
 * 站点常换备用镜像，core 的默认是 `https://www.wnacg.com`，改这里就会重建源。
 */
@Composable
private fun HtmangaSettings() {
    var domain by remember { mutableStateOf(Prefs.getString("htmanga.domain") ?: "") }
    SmallLine("默认 https://www.wnacg.com；主站挂了可以填备用镜像。")
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = domain,
            onValueChange = { domain = it },
            label = { Text("站点域名") },
            placeholder = { Text("https://www.wnacg.com") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                Prefs.putString("htmanga.domain", domain.trim())
                refreshPlatformSources()
            },
        ) { Text("保存") }
    }
}

@Composable
private fun SectionTitle(text: String) {    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingRow(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SmallLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpen: (Site, Long, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = HistoryStore.all()
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("阅读记录") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    TextButton(onClick = { HistoryStore.clear() }) { Text("清空") }
                },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                Text("还没有记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(entries) { e ->
                    val site = runCatching { Site.valueOf(e.site) }.getOrDefault(Site.EHENTAI)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(site, e.id, e.token, e.title) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = e.thumb,
                            contentDescription = e.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(56.dp)
                                .height(76.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                e.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                site.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = site.accent,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 保留一位小数。 */
fun Float.oneDecimalText(): String {
    val i = (this * 10).toInt()
    return "${i / 10}.${i % 10}"
}
