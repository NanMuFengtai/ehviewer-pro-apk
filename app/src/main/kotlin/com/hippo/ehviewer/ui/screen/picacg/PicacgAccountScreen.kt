package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

/**
 * 哔咔账号页（内测）。
 *
 * 哔咔所有业务接口都要登录（列表、详情、阅读），所以这里是进源之前的必经之路。
 * 密码只在成功登录后加密落盘（AndroidKeyStore），401 时用它自动重登一次；
 * 时间不同步（1029）会提示校准系统时间，不会反复重试。
 *
 * 下面还挂了分流/画质/排序三项（Settings），改了会重建源实例；
 * debug 包额外有「内测假数据」开关，用本地假响应把 UI 走通。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.PicacgAccountScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    DrawerHandle(true)

    val state = PicacgRepository.state
    var email by remember(state.email) { mutableStateOf(state.email.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { PicacgRepository.ensureRestored() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = "哔咔账号 · 内测") },
                navigationIcon = { NavigationIcon() },
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            if (state.checking) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (state.signedIn) {
                Text(
                    text = state.email ?: "已登录",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "密码已加密存在本机，登录失效时会自动重登一次；重登失败需要重新登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { scope.launch { PicacgRepository.logout() } },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = "退出登录")
                }
            } else {
                Text(
                    text = "哔咔（picacg）需要登录才能浏览，游客拿不到列表和详情。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    singleLine = true,
                    label = { Text(text = "邮箱") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text(text = "密码") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch {
                            PicacgRepository.login(email.trim(), password)
                            if (PicacgRepository.state.signedIn) password = ""
                        }
                    },
                    enabled = email.isNotBlank() && password.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = "登录")
                }
                state.error?.let { message ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            PicacgTuningBlock()
        }
    }
}

/** 分流 / 画质 / 排序（改了重建源）+ debug 包的内测假数据开关。 */
@Composable
private fun PicacgTuningBlock() {
    var fake by remember { mutableStateOf(Settings.picacgFake.value) }
    var fakeSignedOut by remember { mutableStateOf(PicacgFake.signedOut) }
    var fakeExpiredToken by remember { mutableStateOf(PicacgFake.expiredToken) }

    Text(text = "哔咔设置", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))

    ChoiceRow(
        label = "分流",
        options = listOf("1" to "分流1", "2" to "分流2", "3" to "分流3"),
        current = Settings.picacgChannel.value,
        onSelect = {
            Settings.picacgChannel.value = it
            PicacgRepository.resetSource()
        },
    )
    ChoiceRow(
        label = "图片质量",
        options = listOf("low" to "低", "middle" to "中", "high" to "高", "original" to "原图"),
        current = Settings.picacgImageQuality.value,
        onSelect = {
            Settings.picacgImageQuality.value = it
            PicacgRepository.resetSource()
        },
    )
    ChoiceRow(
        label = "排序",
        options = listOf("dd" to "新到旧", "da" to "旧到新", "ld" to "最多喜欢", "vd" to "最多指名"),
        current = Settings.picacgSort.value,
        onSelect = {
            Settings.picacgSort.value = it
            PicacgRepository.resetSource()
        },
    )

    if (BuildConfig.DEBUG) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = "内测假数据：用本地生成的响应和图片走通 UI，不联网。只有 debug 包有这一项。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FilterChip(
            selected = fake,
            onClick = {
                fake = !fake
                Settings.picacgFake.value = fake
                PicacgRepository.resetSource()
                PicacgRepository.syncState()
            },
            label = { Text(text = if (fake) "内测假数据：开" else "内测假数据：关") },
        )
        if (fake) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "模拟未登录：打开后假数据的业务请求回 code=1005，用来看「网络收藏需要登录」那些界面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            FilterChip(
                selected = fakeSignedOut,
                onClick = {
                    fakeSignedOut = !fakeSignedOut
                    PicacgFake.signedOut = fakeSignedOut
                    PicacgRepository.resetSource()
                    PicacgRepository.syncState()
                },
                label = { Text(text = if (fakeSignedOut) "模拟未登录：开" else "模拟未登录：关") },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "模拟直链过期：打开后正文页直链第一次是过期的（取图回 401），" +
                    "阅读器回详情刷新直链后才能取到图——用来验「401 → 刷新 → 重放一次」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            FilterChip(
                selected = fakeExpiredToken,
                onClick = {
                    fakeExpiredToken = !fakeExpiredToken
                    PicacgFake.expiredToken = fakeExpiredToken
                },
                label = { Text(text = if (fakeExpiredToken) "模拟直链过期：开" else "模拟直链过期：关") },
            )
        }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    current: String,
    onSelect: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, text) ->
                FilterChip(
                    selected = current == value,
                    onClick = { onSelect(value) },
                    label = { Text(text = text) },
                )
            }
        }
    }
}
