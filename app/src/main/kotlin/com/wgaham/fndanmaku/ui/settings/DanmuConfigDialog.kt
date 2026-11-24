package com.wgaham.fndanmaku.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.wgaham.fndanmaku.data.store.DdpAccount
import com.wgaham.fndanmaku.data.store.Settings
import com.wgaham.fndanmaku.di.AppContainer
import kotlinx.coroutines.launch

/**
 * 弹幕来源配置（2026-11-05 定稿）。
 *
 * 两个源，**填了就参与**，没有开关：`danmu_api → nipaplay 中转` 依次降级。
 * 免登录镜像已删除（国内 TLS 被 RST / 限速到几十 B/s，见 `docs/dandanplay-native.md` §6）。
 *
 * 弹窗布局：顶部两个 chip 切源，**一次只显示一个源的字段**——两个源全铺开会高到要滚，
 * 而它们平时只用一个（2026-11-05 用户反馈"太长"）。每个源各有自己的「测试」按钮，
 * 用的都是**输入框里还没保存**的值。
 */
@Composable
fun DanmuConfigDialog(onDismiss: () -> Unit) {
    val settings = AppContainer.settings
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(0) }   // 0 = danmu_api，1 = nipaplay 中转

    var url by remember { mutableStateOf("") }
    // 输入框里不预填默认 TOKEN（2026-11-03 用户要求）：默认值只做灰色占位，
    // 框里空着就表示"用默认"，用户也不用先删掉 87654321 才能填自己的。
    var token by remember { mutableStateOf("") }
    var relayUser by remember { mutableStateOf("") }
    var relayPass by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    // 与登录页（A4）同一套做法：文本按钮切"显示/隐藏"
    var passVisible by remember { mutableStateOf(false) }

    var apiTesting by remember { mutableStateOf(false) }
    var apiResult by remember { mutableStateOf<String?>(null) }
    var relayTesting by remember { mutableStateOf(false) }
    var relayResult by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val (u, t) = settings.danmuConfigOnce()
        url = u
        token = if (t == Settings.DEFAULT_DANMU_TOKEN) "" else t
        val account = settings.ddpAccountOnce()
        relayUser = account.username
        relayPass = account.password
        // 打开时落在"已经配好的那个源"上：只配了中转就默认开中转
        if (u.isBlank() && account.configured) tab = 1
        loaded = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("弹幕来源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        label = { Text("danmu_api") },
                    )
                    FilterChip(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        label = { Text("nipaplay 中转") },
                    )
                }

                // 一行摘要：不用点开就知道"现在到底会不会加载弹幕"
                val apiReady = url.isNotBlank()
                val relayReady = relayUser.isNotBlank() && relayPass.isNotBlank()
                Text(
                    when {
                        apiReady && relayReady -> "两个都配了：先走 danmu_api，失败再走中转"
                        apiReady -> "只配了 danmu_api"
                        relayReady -> "只配了 nipaplay 中转"
                        else -> "都没配，不会加载弹幕"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (apiReady || relayReady) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.padding(top = 4.dp),
                )

                if (tab == 0) {
                    Text(
                        "自建 danmu_api 服务（默认端口 9321）。它自带文件名匹配，命中率最高。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it; apiResult = null },
                        label = { Text("地址（host:port）") },
                        placeholder = { Text("192.168.1.10 或 192.168.1.10:9321") },
                        singleLine = true,
                        enabled = loaded,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it; apiResult = null },
                        label = { Text("TOKEN") },
                        placeholder = { Text(Settings.DEFAULT_DANMU_TOKEN) },
                        singleLine = true,
                        enabled = loaded,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    // 把最终拼出来的地址摊开给用户看：端口省了/写错/多粘了尾巴，这里一眼能发现
                    val preview = AppContainer.danmuRepo.buildBase(url, token.ifBlank { Settings.DEFAULT_DANMU_TOKEN })
                    if (preview.isNotBlank()) {
                        Text(
                            "实际请求：$preview",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    TestRow(
                        label = if (apiTesting) "测试中…" else "测试连通性",
                        enabled = loaded && !apiTesting && url.isNotBlank(),
                        result = apiResult,
                        onClick = {
                            scope.launch {
                                apiTesting = true
                                apiResult = null
                                val t0 = System.currentTimeMillis()
                                val r = runCatching {
                                    AppContainer.danmuRepo.testDanmuApi(
                                        url,
                                        token.ifBlank { Settings.DEFAULT_DANMU_TOKEN },
                                    )
                                }
                                val ms = System.currentTimeMillis() - t0
                                apiResult = r.fold(
                                    { n -> if (n <= 0) "连通，但搜索无结果（$ms ms）" else "连通：搜到 $n 条（$ms ms）" },
                                    { e -> "失败：${e.javaClass.simpleName} ${e.message.orEmpty().take(40)}" },
                                )
                                apiTesting = false
                            }
                        },
                    )
                } else {
                    Text(
                        "用弹弹play 账号登录 nipaplay 中转，从中转拉原生弹幕。网关地址内置，不用填。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    OutlinedTextField(
                        value = relayUser,
                        onValueChange = { relayUser = it; relayResult = null },
                        label = { Text("弹弹play 账号") },
                        singleLine = true,
                        enabled = loaded,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    OutlinedTextField(
                        value = relayPass,
                        onValueChange = { relayPass = it; relayResult = null },
                        label = { Text("密码（明文存在本机）") },
                        singleLine = true,
                        enabled = loaded,
                        visualTransformation = if (passVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(
                                onClick = { passVisible = !passVisible },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                Text(
                                    if (passVisible) "隐藏" else "显示",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    TestRow(
                        label = if (relayTesting) "测试中…" else "测试账号",
                        enabled = loaded && !relayTesting,
                        result = relayResult,
                        onClick = {
                            scope.launch {
                                relayTesting = true
                                relayResult = null
                                if (relayUser.isBlank() || relayPass.isBlank()) {
                                    relayResult = "账号或密码为空"
                                } else {
                                    val t0 = System.currentTimeMillis()
                                    val r = runCatching {
                                        AppContainer.danmuRepo.testRelayAccount(relayUser, relayPass)
                                    }
                                    val ms = System.currentTimeMillis() - t0
                                    relayResult = r.fold(
                                        { ok -> ok ?: "登录失败（账号密码错误或中转不可达，$ms ms）" },
                                        { e -> "失败：${e.javaClass.simpleName} ${e.message.orEmpty().take(40)}" },
                                    )
                                }
                                relayTesting = false
                            }
                        },
                    )
                    Text(
                        "账号密码只存本机，仅用于向中转换 token。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    settings.setDanmuConfig(url, token.ifBlank { Settings.DEFAULT_DANMU_TOKEN })
                    settings.setDdpAccount(DdpAccount(username = relayUser.trim(), password = relayPass))
                    onDismiss()
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 一行「测试按钮 + 结果文字」 */
@Composable
private fun TestRow(
    label: String,
    enabled: Boolean,
    result: String?,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onClick, enabled = enabled) { Text(label) }
        result?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
