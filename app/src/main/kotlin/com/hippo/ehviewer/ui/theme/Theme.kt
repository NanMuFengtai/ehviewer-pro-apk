package com.hippo.ehviewer.ui.theme

import android.app.WallpaperManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.scrollbar.LocalScrollbarStyle
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.ehviewer.core.ui.component.scrollbarStyle
import com.ehviewer.core.util.isAtLeastOMR1
import com.ehviewer.core.util.isAtLeastS
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.materialkolor.dynamicColorScheme

fun ColorScheme.amoled(amoled: Boolean) = if (amoled) {
    copy(
        surface = Color.Black,
        onSurface = Color.White,
        background = Color.Black,
        onBackground = Color.White,
    )
} else {
    this
}

/**
 * 品牌配色（docs/design/DESIGN-SPEC.md §1.5）。
 *
 * 浅色用 `BrandInk` 当 primary：品牌粉 `#F986B1` 在浅底上只有 2.3:1，做正文色看不清，
 * 所以粉只做 `primaryContainer`，ink 才用来写字。
 */
private val HwLightScheme = lightColorScheme(
    primary = Color(0xFFB23B68),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF986B1),
    onPrimaryContainer = Color(0xFF23101A),
    background = Color(0xFFFBF5F5),
    onBackground = Color(0xFF241A1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF241A1E),
    surfaceVariant = Color(0xFFF2E9EB),
    onSurfaceVariant = Color(0xFF6B5C62),
    outline = Color(0xFFE6DCDE),
    error = Color(0xFFB3372F),
)

private val HwDarkScheme = darkColorScheme(
    primary = Color(0xFFF986B1),
    onPrimary = Color(0xFF23101A),
    primaryContainer = Color(0xFFB23B68),
    onPrimaryContainer = Color(0xFFFFE3EC),
    background = Color(0xFF121114),
    onBackground = Color(0xFFF5F1F3),
    surface = Color(0xFF1A181C),
    onSurface = Color(0xFFF5F1F3),
    surfaceVariant = Color(0xFF221F24),
    onSurfaceVariant = Color(0xFFB9B2B8),
    outline = Color(0xFF343038),
    error = Color(0xFFF2786C),
)

@Composable
fun EhTheme(useDarkTheme: Boolean, content: @Composable () -> Unit) {
    val amoled by Settings.blackDarkTheme.collectAsState()
    val context = LocalContext.current
    val dynamic by Settings.dynamicColor.collectAsState()
    val colors = when {
        // 默认走品牌配色：粉色是 HentaiWorld 的身份，不能跟着壁纸漂
        !dynamic && useDarkTheme -> HwDarkScheme.amoled(amoled)
        !dynamic -> HwLightScheme
        isAtLeastS -> if (useDarkTheme) {
            dynamicDarkColorScheme(context).amoled(amoled)
        } else {
            dynamicLightColorScheme(context)
        }
        else -> {
            val color = if (isAtLeastOMR1) extractWallPaperPalette() else null
            if (color != null) {
                dynamicColorScheme(
                    primary = color.first,
                    isDark = useDarkTheme,
                    isAmoled = amoled,
                    secondary = color.second,
                    tertiary = color.third,
                )
            } else {
                if (useDarkTheme) darkColorScheme().amoled(amoled) else expressiveLightColorScheme()
            }
        }
    }

    MaterialTheme(colorScheme = colors, motionScheme = CustomMotionScheme) {
        val scrollbarStyle = scrollbarStyle(color = MaterialTheme.colorScheme.primary)
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            LocalScrollbarStyle provides scrollbarStyle,
            content = content,
        )
    }
}

@Composable
fun Color.scrim() = copy(alpha = if (isSystemInDarkTheme()) 0.5f else 0.9f)

typealias WallPaperPalette = Triple<Color, Color?, Color?>

@Composable
@RequiresApi(Build.VERSION_CODES.O_MR1)
fun extractWallPaperPalette(): WallPaperPalette? {
    val colors = WallpaperManager.getInstance(LocalContext.current)?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) ?: return null
    val primary = colors.primaryColor.toArgb().let { Color(it) }
    val secondary = colors.secondaryColor?.toArgb()?.let { Color(it) }
    val tertiary = colors.tertiaryColor?.toArgb()?.let { Color(it) }
    return WallPaperPalette(primary, secondary, tertiary)
}

// https://issuetracker.google.com/363892346
object CustomMotionScheme : MotionScheme by MotionScheme.expressive() {
    override fun <T> defaultSpatialSpec() = defaultEffectsSpec<T>()
}
