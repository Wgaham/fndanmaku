package com.wgaham.fndanmaku.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wgaham.fndanmaku.data.store.CacheCleaner
import com.wgaham.fndanmaku.data.store.DanmuPrefs
import com.wgaham.fndanmaku.data.store.PlayPrefs
import com.wgaham.fndanmaku.data.store.Settings
import com.wgaham.fndanmaku.R
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.player.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * E1 设置中心（2026-11-03）：弹幕服务 / 播放偏好 / 清理缓存 / 关于。
 *
 * 不做列表页 + 二级页那一套：整个设置一屏滚完，个人项目没必要多一层导航。
 * 「服务器切换」已删（见 TASKS.md `[M4-DEL1]`），换服务器走登录页「历史」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val settings = AppContainer.settings
    val cleaner = AppContainer.cacheCleaner
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var showDanmuConfig by remember { mutableStateOf(false) }
    var autoNext by remember { mutableStateOf(true) }
    var defaultSpeed by remember { mutableStateOf(1f) }
    var danmuPrefs by remember { mutableStateOf(DanmuPrefs()) }
    var cacheText by remember { mutableStateOf("计算中…") }
    var clearing by remember { mutableStateOf(false) }
    var showClearCache by remember { mutableStateOf(false) }
    var mappingText by remember { mutableStateOf("计算中…") }
    var mappingClearing by remember { mutableStateOf(false) }
    var showClearMapping by remember { mutableStateOf(false) }

    // 读偏好 + 量两块占用（要遍历目录/stat 文件，放 IO）
    LaunchedEffect(Unit) {
        val p = runCatching { settings.playPrefs() }.getOrDefault(PlayPrefs())
        autoNext = p.autoNext
        defaultSpeed = p.defaultSpeed
        danmuPrefs = runCatching { settings.danmuPrefsOnce() }.getOrDefault(DanmuPrefs())
        cacheText = withContext(Dispatchers.IO) { CacheCleaner.formatSize(cleaner.sizeBytes()) }
        mappingText = withContext(Dispatchers.IO) {
            CacheCleaner.formatSize(AppContainer.danmuStore.mappingDataSize())
        }
    }

    // 清播放缓存的实际动作：弹框确认后才执行（2026-11-09 用户要求两项都先确认）
    fun doClearCache() {
        if (clearing) return
        clearing = true
        scope.launch {
            val freed = withContext(Dispatchers.IO) { cleaner.clear() }
            cacheText = withContext(Dispatchers.IO) { CacheCleaner.formatSize(cleaner.sizeBytes()) }
            clearing = false
            Toast.makeText(context, "已清理 ${CacheCleaner.formatSize(freed)}", Toast.LENGTH_SHORT).show()
        }
    }

    if (showDanmuConfig) DanmuConfigDialog(onDismiss = { showDanmuConfig = false })

    if (showClearCache) {
        AlertDialog(
            onDismissRequest = { showClearCache = false },
            title = { Text("清理播放缓存？") },
            text = {
                Text(
                    "会清掉海报磁盘缓存、外挂字幕临时文件和已下载的弹幕缓存。\n" +
                        "清完后海报需要重新加载、弹幕需要重新下载，弹幕会重新向服务端请求一次。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearCache = false
                    doClearCache()
                }) { Text("清理") }
            },
            dismissButton = { TextButton(onClick = { showClearCache = false }) { Text("取消") } },
        )
    }

    if (showClearMapping) {
        AlertDialog(
            onDismissRequest = { showClearMapping = false },
            title = { Text("清理弹幕映射？") },
            text = {
                Text(
                    "会删除全部单集映射、季级手动绑定和时间轴校准。\n" +
                        "清理后每一集都要重新匹配（自动匹配会重跑，手动绑定的番需要自己再绑一次），" +
                        "已下载的弹幕缓存不受影响。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearMapping = false
                    mappingClearing = true
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) { AppContainer.danmuStore.clearMappingData() }
                        mappingText = withContext(Dispatchers.IO) {
                            CacheCleaner.formatSize(AppContainer.danmuStore.mappingDataSize())
                        }
                        mappingClearing = false
                        // 和上面「清理播放缓存」同一个口径：就报释放量，不额外解释"没有可清理的"
                        Toast.makeText(
                            context,
                            "已清理弹幕映射 ${CacheCleaner.formatSize(freed)}",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }) { Text("清理") }
            },
            dismissButton = { TextButton(onClick = { showClearMapping = false }) { Text("取消") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    Text(
                        "←",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.clickable(onClick = onBack).padding(12.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            GroupCard("弹幕") {
                ActionRow("弹幕服务", "›") { showDanmuConfig = true }
            }

            GroupCard("播放偏好") {
                // 默认倍速：左右点箭头选，不走 Slider（倍速档位是离散的 7 档）
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("默认倍速", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Stepper(
                        value = "${trimSpeed(defaultSpeed)}X",
                        onPrev = {
                            val i = PlayerViewModel.SPEEDS.indexOfFirst { it >= defaultSpeed - 0.01f }
                            val next = PlayerViewModel.SPEEDS[(i - 1).coerceAtLeast(0)]
                            defaultSpeed = next
                            save(settings, scope, next, autoNext)
                        },
                        onNext = {
                            val i = PlayerViewModel.SPEEDS.indexOfFirst { it >= defaultSpeed - 0.01f }
                            val next = PlayerViewModel.SPEEDS[(i + 1).coerceAtMost(PlayerViewModel.SPEEDS.lastIndex)]
                            defaultSpeed = next
                            save(settings, scope, next, autoNext)
                        },
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("播放完自动连播下一集", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Switch(
                        checked = autoNext,
                        onCheckedChange = { v ->
                            autoNext = v
                            save(settings, scope, defaultSpeed, v)
                        },
                    )
                }
                // 全局弹幕开关（2026-11-11）：关掉后起播**不拉取**弹幕。
                // 播放页弹幕浮窗里的那个开关只是"本次播放"的临时显示开关，不会改这里；
                // 反过来，全局关着时在播放页手动打开，也会拉取并显示到本次播放结束。
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("显示弹幕", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Switch(
                        checked = danmuPrefs.enabled,
                        onCheckedChange = { v ->
                            val p = danmuPrefs.copy(enabled = v)
                            danmuPrefs = p
                            scope.launch { settings.setDanmuPrefs(p) }
                        },
                    )
                }
            }

            GroupCard("存储") {
                ActionRow(
                    title = "清理播放缓存",
                    trailing = if (clearing) "清理中…" else cacheText,
                ) {
                    // 只弹框，实际清理在 doClearCache() 里（确认之后才动文件）
                    if (clearing) return@ActionRow
                    showClearCache = true
                }
                // 和上面那条的区别：缓存可再生，这条删的是"匹配成果"（mapping / 季绑定 / 校准），
                // 所以必须二次确认（2026-11-09 用户要求）；右侧显示这三个文件的总大小
                ActionRow(
                    title = "清理弹幕映射",
                    trailing = if (mappingClearing) "清理中…" else mappingText,
                ) {
                    if (mappingClearing) return@ActionRow
                    showClearMapping = true
                }
            }

            GroupCard("关于") {
                // 版本号来自 version.properties（build.gradle 转成 resValue 字符串）
                ActionRow("版本", stringResource(R.string.app_version), clickable = false) {}
            }
        }
    }
}

/** 存播放偏好：两个字段整块写（Settings 里是一段 JSON） */
private fun save(
    settings: Settings,
    scope: CoroutineScope,
    speed: Float,
    autoNext: Boolean,
) {
    scope.launch { runCatching { settings.setPlayPrefs(PlayPrefs(speed, autoNext)) } }
}

private fun trimSpeed(s: Float): String =
    if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()

@Composable
private fun Stepper(value: String, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        StepButton("−", onPrev)
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        StepButton("+", onNext)
    }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun GroupCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = 16.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
            content = content,
        )
    }
}

@Composable
private fun ActionRow(
    title: String,
    trailing: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    clickable: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = valueColor)
        Spacer(Modifier.weight(1f))
        if (trailing.isNotEmpty()) {
            Text(
                trailing,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
