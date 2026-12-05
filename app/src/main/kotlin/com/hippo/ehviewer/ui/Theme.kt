package com.hippo.ehviewer.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import com.ehviewer.core.ui.util.ProvideVectorPainterCache
import com.hippo.ehviewer.ui.theme.EhTheme
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.LocalGlobalDialogState
import com.ramcosta.composedestinations.animations.NavHostAnimatedDestinationStyle
import me.zhanghai.compose.preference.ProvidePreferenceTheme
import me.zhanghai.compose.preference.preferenceTheme

inline fun ComponentActivity.setMD3Content(crossinline content: @Composable DialogState.() -> Unit) = setContent {
    EhTheme(useDarkTheme = isSystemInDarkTheme()) {
        val theme = preferenceTheme(
            iconColor = MaterialTheme.colorScheme.primary,
            titleTextStyle = MaterialTheme.typography.titleMedium,
        )
        ProvidePreferenceTheme(theme) {
            ProvideVectorPainterCache {
                val dialogState = remember { DialogState() }
                CompositionLocalProvider(LocalGlobalDialogState provides dialogState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        content(dialogState)
                        dialogState.Place()
                    }
                }
            }
        }
    }
}

private typealias Ty = AnimatedContentTransitionScope<NavBackStackEntry>

/**
 * 页面转场。
 *
 * 原来是直接调库里的 materialSharedAxisXIn，时长和曲线都跟着库走（实测约 400ms），
 * 转场期间新页面还在请求数据、解码封面，时间一长就有"点完要等一下"的感觉。
 *
 * 这里自己写：轻微横向位移 + 淡入淡出，进场 220ms、退场 180ms，曲线统一缓出。
 * 位移只占屏宽的 1/8，够表达层级，又不会让两页同时移动很远——那是掉帧的主要来源。
 */
@Composable
fun rememberEhNavAnim(): NavHostAnimatedDestinationStyle {
    return remember {
        val enter = tween<IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)
        val exit = tween<IntOffset>(durationMillis = 180, easing = FastOutSlowInEasing)
        val fadeInSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
        val fadeOutSpec = tween<Float>(durationMillis = 150, easing = FastOutSlowInEasing)
        object : NavHostAnimatedDestinationStyle() {
            override val enterTransition: Ty.() -> EnterTransition = {
                slideInHorizontally(enter) { width -> width / 8 } + fadeIn(fadeInSpec)
            }
            override val exitTransition: Ty.() -> ExitTransition = {
                slideOutHorizontally(exit) { width -> -width / 16 } + fadeOut(fadeOutSpec)
            }
            override val popEnterTransition: Ty.() -> EnterTransition = {
                slideInHorizontally(enter) { width -> -width / 8 } + fadeIn(fadeInSpec)
            }
            override val popExitTransition: Ty.() -> ExitTransition = {
                slideOutHorizontally(exit) { width -> width / 16 } + fadeOut(fadeOutSpec)
            }
        }
    }
}
