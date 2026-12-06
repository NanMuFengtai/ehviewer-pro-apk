package com.hippo.ehviewer.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.reader.AutoPageController
import com.ehviewer.core.util.isAtLeastP
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState

@Composable
fun ReaderGeneralSetting() = Column(modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
    SpinnerChoice(
        title = stringResource(id = R.string.pref_reader_theme),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.reader_themes),
        values = integerArrayResource(id = com.hippo.ehviewer.R.array.reader_themes_values).toList(),
        field = Settings.readerTheme.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_show_page_number),
        field = Settings.showPageNumber.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_preview_first),
        field = Settings.readerPreviewFirst.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_fast_mode),
        description = stringResource(id = R.string.pref_reader_fast_mode_summary),
        field = Settings.readerFastMode.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_show_reader_seekbar),
        field = Settings.showReaderSeekbar.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_double_tap_to_zoom),
        field = Settings.doubleTapToZoom.asMutableState(),
    )
    val fullscreen = Settings.fullscreen.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_fullscreen),
        field = fullscreen,
    )
    val view = LocalView.current
    val hasDisplayCutout = remember(view) { isAtLeastP && view.rootWindowInsets.displayCutout != null }
    if (hasDisplayCutout) {
        AnimatedVisibility(visible = fullscreen.value) {
            SwitchChoice(
                title = stringResource(id = R.string.pref_cutout_short),
                field = Settings.cutoutShort.asMutableState(),
            )
        }
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_keep_screen_on),
        field = Settings.keepScreenOn.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_read_with_long_tap),
        field = Settings.readerLongTapAction.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_page_transitions),
        field = Settings.pageTransitions.asMutableState(),
    )
    val volume = Settings.readWithVolumeKeys.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.settings_read_volume_page),
        field = volume,
    )
    AnimatedVisibility(visible = volume.value) {
        Column {
            SwitchChoice(
                title = stringResource(id = R.string.settings_read_reverse_volume),
                field = Settings.readWithVolumeKeysInverted.asMutableState(),
            )
            SwitchChoice(
                title = stringResource(id = R.string.pref_volume_key_hint),
                field = Settings.volumeKeyHint.asMutableState(),
            )
        }
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_auto_next_chapter),
        description = stringResource(id = R.string.pref_reader_auto_next_chapter_summary),
        field = Settings.autoNextChapter.asMutableState(),
    )
    val autoPage = Settings.autoPage.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_auto_page),
        description = stringResource(id = R.string.pref_auto_page_summary),
        field = autoPage,
    )
    AnimatedVisibility(visible = autoPage.value) {
        Column {
            val interval = Settings.autoPageInterval.asMutableState()
            SliderChoice(
                startSlot = { Text(text = stringResource(id = R.string.pref_auto_page_interval)) },
                endSlot = { Text(text = "${interval.value}s") },
                range = AutoPageController.MIN_INTERVAL_MS.toInt() / 1000..AutoPageController.MAX_INTERVAL_SECONDS,
                field = interval,
            )
            SwitchChoice(
                title = stringResource(id = R.string.pref_auto_page_loop),
                field = Settings.autoPageLoop.asMutableState(),
            )
        }
    }
}
