package com.hippo.ehviewer.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hippo.ehviewer.Sites

/**
 * 抽屉顶部的源胶囊（折叠态）：平时只显示当前源，点一下在原位展开六行。
 *
 * 规范见 docs/design/IA-UNIFIED.md §1.2。旧的六段硬编码胶囊不再铺在抽屉里——
 * 六个字挤一行在窄屏上按不准，也看不出「当前是哪个源」。
 */
@Composable
fun SourceCapsule(
    site: Int,
    onSwitch: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        Sites.EH to "E-Hentai",
        Sites.NHENTAI to "nhentai",
        Sites.HITOMI to "hitomi",
        Sites.HTMANGA to "绅士漫画",
        Sites.JM to "禁漫",
        Sites.PICACG to "哔咔",
    )
    var expanded by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == site } ?: options[0]
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(180),
        label = "sourceArrow",
    )

    Column(modifier = modifier.animateContentSize(tween(180))) {
        Surface(
            onClick = { expanded = !expanded },
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().height(40.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(10.dp).background(SiteAccent.of(current.first), CircleShape),
                )
                Text(
                    text = current.second,
                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp).rotate(arrowRotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180)),
            exit = shrinkVertically(tween(180)),
        ) {
            Column {
                options.forEach { (key, label) ->
                    val selected = key == site
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) SiteAccent.of(key).copy(alpha = 0.08f) else Color.Transparent,
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                expanded = false
                                if (!selected) onSwitch(key)
                            }
                            .padding(horizontal = 12.dp)
                            .height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Start,
                    ) {
                        Box(modifier = Modifier.size(10.dp).background(SiteAccent.of(key), CircleShape))
                        Text(
                            text = label,
                            modifier = Modifier.weight(1f).padding(start = 10.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = SiteAccent.of(key),
                            )
                        }
                    }
                }
            }
        }
    }
}
