package com.hippo.ehviewer.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import eu.kanade.tachiyomi.ui.reader.setting.OrientationType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType

@Composable
fun ReaderModeSetting(isWebtoon: Boolean) = Column(modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
    val readingMode = Settings.readingMode.asMutableState()
    SpinnerChoice(
        title = stringResource(id = R.string.pref_category_reading_mode),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.viewers_selector),
        values = ReadingModeType.entries.map { it.prefValue },
        field = readingMode,
    )
    val isTwoPage = readingMode.value == ReadingModeType.TWO_PAGE.prefValue ||
        readingMode.value == ReadingModeType.TWO_PAGE_REVERSED.prefValue
    AnimatedVisibility(visible = isTwoPage) {
        SwitchChoice(
            title = stringResource(id = R.string.two_page_cover_alone),
            field = Settings.twoPageCoverAlone.asMutableState(),
        )
    }
    SpinnerChoice(
        title = stringResource(id = R.string.rotation_type),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.rotation_type),
        values = OrientationType.entries.map { it.prefValue },
        field = Settings.orientationMode.asMutableState(),
    )
    Spacer(modifier = Modifier.size(16.dp))
    Crossfade(targetState = isWebtoon, label = "Setting") { webtoon ->
        if (webtoon) {
            WebtoonSetting()
        } else {
            PagerSetting()
        }
    }
}

@Composable
private fun PagerSetting() = Column {
    Text(
        text = stringResource(id = R.string.pager_viewer),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val pagerNav = Settings.readerPagerNav.asMutableState()
    SpinnerChoice(
        title = stringResource(id = R.string.pref_viewer_nav),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.pager_nav),
        values = listOf(0, 1, 2, 3, 4, 5, 6),
        field = pagerNav,
    )
    AnimatedVisibility(visible = pagerNav.value == 6) {
        CustomTapZoneSetting()
    }
    AnimatedVisibility(visible = pagerNav.value != 5 && pagerNav.value != 6) {
        Column {
            SpinnerChoice(
                title = stringResource(id = R.string.pref_read_with_tapping_inverted),
                entries = stringArrayResource(id = com.hippo.ehviewer.R.array.invert_tapping_mode),
                values = listOf(0, 1, 2, 3),
                field = Settings.readerPagerNavInverted.asMutableState(),
            )
            SwitchChoice(
                title = stringResource(id = R.string.pref_navigate_pan),
                field = Settings.navigateToPan.asMutableState(),
            )
        }
    }
    val scaleType = Settings.imageScaleType.asMutableState()
    SpinnerChoice(
        title = stringResource(id = R.string.pref_image_scale_type),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.image_scale_type),
        values = listOf(1, 2, 3, 4, 5, 6),
        field = scaleType,
    )
    AnimatedVisibility(visible = scaleType.value == 1) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_landscape_zoom),
            field = Settings.landscapeZoom.asMutableState(),
        )
    }
    SpinnerChoice(
        title = stringResource(id = R.string.pref_zoom_start),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.zoom_start),
        values = listOf(1, 2, 3, 4),
        field = Settings.zoomStart.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_crop_borders),
        field = Settings.cropBorder.asMutableState(),
    )
}

@Composable
private fun WebtoonSetting() = Column {
    Text(
        text = stringResource(id = R.string.webtoon_viewer),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val webtoonNav = Settings.readerWebtoonNav.asMutableState()
    SpinnerChoice(
        title = stringResource(id = R.string.pref_viewer_nav),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.webtoon_nav),
        values = listOf(0, 1, 2, 3, 4, 5, 6),
        field = webtoonNav,
    )
    AnimatedVisibility(visible = webtoonNav.value == 6) {
        CustomTapZoneSetting()
    }
    AnimatedVisibility(visible = webtoonNav.value != 5 && webtoonNav.value != 6) {
        SpinnerChoice(
            title = stringResource(id = R.string.pref_read_with_tapping_inverted),
            entries = stringArrayResource(id = com.hippo.ehviewer.R.array.invert_tapping_mode),
            values = listOf(0, 1, 2, 3),
            field = Settings.readerWebtoonNavInverted.asMutableState(),
        )
    }
    SpinnerChoice(
        title = stringResource(id = R.string.pref_webtoon_side_padding),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.webtoon_side_padding),
        values = integerArrayResource(id = com.hippo.ehviewer.R.array.webtoon_side_padding_values).toList(),
        field = Settings.webtoonSidePadding.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_crop_borders),
        field = Settings.cropBorder.asMutableState(),
    )
}

/** 自定义点按区域：三个动作 + 左右热区宽度（中间自动占剩余）。 */
@Composable
private fun CustomTapZoneSetting() = Column {
    Text(
        text = stringResource(id = R.string.custom_nav),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SpinnerChoice(
        title = stringResource(id = R.string.tap_zone_left),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.nav_action_choices),
        values = listOf(0, 1, 2, 3),
        field = Settings.readerTapZoneLeft.asMutableState(),
    )
    SpinnerChoice(
        title = stringResource(id = R.string.tap_zone_center),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.nav_action_choices),
        values = listOf(0, 1, 2, 3),
        field = Settings.readerTapZoneCenter.asMutableState(),
    )
    SpinnerChoice(
        title = stringResource(id = R.string.tap_zone_right),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.nav_action_choices),
        values = listOf(0, 1, 2, 3),
        field = Settings.readerTapZoneRight.asMutableState(),
    )
    val edge = Settings.readerTapZoneEdge.asMutableState()
    SliderChoice(
        startSlot = { Text(text = stringResource(id = R.string.tap_zone_edge)) },
        endSlot = { Text(text = "${edge.value}%") },
        range = 0..TapZoneConfig.MAX_EDGE_PERCENT,
        field = edge,
    )
}
