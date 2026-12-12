package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.ui.navItemsOf
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 当前源自己的二级页入口，贴在源标签条下面一行（订阅/热门/排行/收藏/标签/分类…）。
 *
 * 为什么从抽屉的「更多」搬到这里：用户在抽屉里点「更多」要先在六个源里挑一次，
 * 挑完才发现自己是哪个源——多一层没有信息量的选择。现在它跟着当前源走，
 * 滑到哪个源就显示哪个源的二级页，站主页不再重复列一遍（那就是当前这一页）。
 *
 * 绅士漫画只有一个主页、没有二级页，这一行整行不显示，不留空条。
 */
@Composable
fun SourceSubTabStrip(
    site: Int,
    navigator: DestinationsNavigator,
    modifier: Modifier = Modifier,
) {
    val entries = navItemsOf(site, PicacgRepository.signedIn()).drop(1)
    if (entries.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        entries.forEach { entry ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .clickable { navigator.navigate(entry.direction) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = entry.icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(id = entry.label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
