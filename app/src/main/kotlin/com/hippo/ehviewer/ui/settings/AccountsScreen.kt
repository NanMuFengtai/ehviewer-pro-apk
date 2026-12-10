package com.hippo.ehviewer.ui.settings

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.network.EhCookieStore
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.jm.JmAuth
import com.hippo.ehviewer.nhentai.NhentaiSession
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.EhAccountScreenDestination
import com.hippo.ehviewer.ui.destinations.JmLoginScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiAccountScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgAccountScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 账号总入口。
 *
 * 用户 12-10 的要求：「账号归账号、页面功能归页面」——所有站点的登录态收到这一页，
 * 一行一个站；换源、站点筛选、列表模式那些只影响浏览的设置留在各自页面里，不再混进账号。
 *
 * 这一页只做状态展示与导航，各站自己的登录/退出表单仍在原页面，避免把四套完全不同的
 * 登录流程塞进一个文件。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.AccountsScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    // 禁漫的登录态平时是进到禁漫页面才 load 的，账号页要显示状态就得自己先读一次
    LaunchedEffect(Unit) { JmAuth.load() }
    val hasSignedIn by Settings.hasSignedIn.collectAsState()
    val ehDisplayName by Settings.displayName.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = "账号") },
                navigationIcon = { NavigationIcon() },
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .verticalScroll(rememberScrollState()),
        ) {
            AccountRow(
                title = "E-Hentai / ExHentai",
                summary = if (hasSignedIn) {
                    // Cookie 登录不会写 displayName，退一步显示会员号，总比一句「已登录」有用
                    ehDisplayName?.takeIf { it.isNotBlank() }
                        ?: EhCookieStore.getIdentityCookies()
                            .firstOrNull { it.first == EhCookieStore.KEY_IPB_MEMBER_ID }
                            ?.second
                            ?.let { "会员 $it" }
                        ?: "已登录"
                } else {
                    "未登录"
                },
                onClick = { navigator.navigate(EhAccountScreenDestination) },
            )
            AccountRow(
                title = stringResource(R.string.settings_nhentai_account),
                summary = if (NhentaiSession.isSignedIn) NhentaiSession.username.ifBlank { "已登录" } else "未登录",
                onClick = { navigator.navigate(NhentaiAccountScreenDestination) },
            )
            AccountRow(
                title = stringResource(R.string.settings_picacg_account),
                summary = PicacgRepository.state.let { state ->
                    when {
                        state.checking -> "检查登录态…"
                        state.signedIn -> state.email ?: "已登录"
                        else -> "未登录"
                    }
                },
                onClick = { navigator.navigate(PicacgAccountScreenDestination) },
            )
            AccountRow(
                title = "禁漫天堂",
                summary = JmAuth.user?.let { it.username.ifBlank { "已登录" } } ?: "未登录",
                onClick = { navigator.navigate(JmLoginScreenDestination) },
            )
        }
    }
}

@Composable
private fun AccountRow(title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text = title) },
        supportingContent = { Text(text = summary) },
        leadingContent = { Icon(imageVector = Icons.Default.AccountCircle, contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
