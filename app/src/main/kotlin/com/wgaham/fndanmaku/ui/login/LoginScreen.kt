package com.wgaham.fndanmaku.ui.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.wgaham.fndanmaku.ui.component.LoadingSpinner
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.data.store.ServerCfg
import com.wgaham.fndanmaku.di.AppContainer
import kotlin.math.min

@Composable
fun LoginScreen(onLoggedIn: () -> Unit) {
    val vm: LoginViewModel = viewModel(
        factory = viewModelFactory {
            initializer { LoginViewModel(AppContainer.repo, AppContainer.settings) }
        }
    )
    val state by vm.state.collectAsStateWithLifecycle()

    // 需求（2026-11-02）：登录中按返回 = 打断这次登录，停在登录页；不在登录中时返回键不拦。
    // 局域网地址连不通会一直等到 10s 连接超时，不该让用户干等。
    BackHandler(enabled = state.loading) { vm.cancelLogin() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 表单列（2026-11-08）：横屏平板（960dp 宽）下 fillMaxWidth 的输入框会被拉成一条横贯屏幕的长条，
        // 这里限 420dp 并居中；手机竖屏可用宽只有 392dp，widthIn 等于没生效，观感不变。
        // 服务器历史下拉的宽度取自输入框实测宽度（fieldBounds.width），所以自动跟着变窄。
        Column(
            modifier = Modifier.widthIn(max = LOGIN_FORM_MAX_WIDTH).fillMaxWidth(),
        ) {
            Text("肥牛Player", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(28.dp))

            // 需求（2026-11-02）：已保存服务器从"一行 chip 横排"改成输入框内的「历史」按钮。
            // 原来的 Row 不换行，第 3 台起就顶出屏幕；而且服务器一多整页都被撑开。
            // 展示形态第二版：**输入框正下方的下拉浮层**（`Popup`，宽度跟输入框一致）。
            var showHistory by remember { mutableStateOf(false) }
            var fieldBounds by remember { mutableStateOf(Rect.Zero) }
            val density = LocalDensity.current
            val windowHeight = LocalWindowInfo.current.containerSize.height

            Box(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = state.url,
                    onValueChange = vm::onUrlChange,
                    label = { Text("服务器地址") },
                    placeholder = { Text("192.168.1.10:5666") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    trailingIcon = if (state.servers.isEmpty()) {
                        null
                    } else {
                        {
                            TextButton(
                                onClick = { showHistory = true },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                Text("历史", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { fieldBounds = it.boundsInWindow() },
                )

                if (showHistory && state.servers.isNotEmpty()) {
                    val rows = min(state.servers.size, SERVER_VISIBLE_ROWS).coerceAtLeast(1)
                    val listHeightPx = with(density) { (SERVER_ROW_HEIGHT * rows).toPx() }.toInt()
                    val fieldHeight = fieldBounds.height.toInt()
                    // 输入框下方放不下就翻到上方——登录页在页面中部，键盘弹出后下面经常不够高
                    val openUp = fieldBounds.bottom + listHeightPx > windowHeight - with(density) { 8.dp.toPx() }
                    Popup(
                        alignment = Alignment.TopStart,
                        offset = IntOffset(0, if (openUp) -(fieldHeight + listHeightPx) else fieldHeight),
                        onDismissRequest = { showHistory = false },
                        properties = PopupProperties(focusable = true),
                    ) {
                        ServerHistoryDropdown(
                            servers = state.servers,
                            width = with(density) { fieldBounds.width.toDp() },
                            onPick = {
                                vm.selectServer(it)
                                showHistory = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = state.username,
                onValueChange = vm::onUsernameChange,
                label = { Text("用户名") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            // 需求 A4：密码可见性切换。不加独立 HTTPS 开关/FN ID（DEVELOPMENT.md §1.3）
            var passwordVisible by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = state.password,
                onValueChange = vm::onPasswordChange,
                label = { Text("密码") },
                singleLine = true,
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                trailingIcon = {
                    TextButton(
                        onClick = { passwordVisible = !passwordVisible },
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Text(if (passwordVisible) "隐藏" else "显示", style = MaterialTheme.typography.labelLarge)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.error != null) {
                Spacer(Modifier.height(12.dp))
                Text(state.error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { vm.submit(onLoggedIn) },
                enabled = !state.loading,
                // 加载中仍然保持主色底（只是不可点），不要退成禁用灰：
                // 禁用灰底 + 深色的 onPrimary 圆弧＝几乎看不见（2026-11-03 用户反馈"看不清楚"）
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.primary,
                    disabledContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                if (state.loading) {
                    // 20dp 的正方形画布，不再被 Button 的约束压成椭圆；深色弧画在主色底上才看得清
                    LoadingSpinner(size = 22.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("登录")
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

/** 弹窗/下拉里的一行高度 */
private val SERVER_ROW_HEIGHT = 56.dp

/**
 * 登录表单最大宽度（2026-11-08）。
 * 手机竖屏屏宽 392dp、减去左右各 28dp 后只有 336dp，这条上限不会触发；
 * 平板横屏（1200×1920 @320dpi → 960×600dp）可用宽 904dp，不限制就会把输入框拉成一条长条。
 * 420dp 大约是一屏放得下 3 个输入框、又不至于显得空旷的宽度。
 */
private val LOGIN_FORM_MAX_WIDTH = 420.dp

/** 最多露出几行，超出靠滚动（2026-11-02 用户要求：3 行，可滑，右侧有滑动条） */
private const val SERVER_VISIBLE_ROWS = 3

/**
 * 历史服务器下拉（2026-11-02 第二版，当前在用）：贴在服务器地址输入框正下方，
 * **宽度与输入框一致**，最多露 3 行，超出可滚动，右侧细滚动条。
 * 没用 M3 的 DropdownMenu：它的宽度是内容撑的，贴不齐输入框，而且内部有自己的一层
 * verticalScroll，再往里塞滚动条要跟它抢。
 */
@Composable
private fun ServerHistoryDropdown(
    servers: List<ServerCfg>,
    width: Dp,
    onPick: (ServerCfg) -> Unit,
) {
    val scroll = rememberScrollState()
    val rows = min(servers.size, SERVER_VISIBLE_ROWS).coerceAtLeast(1)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        modifier = Modifier.width(width),
    ) {
        Box(Modifier.height(SERVER_ROW_HEIGHT * rows)) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                servers.forEach { cfg -> ServerRow(cfg) { onPick(cfg) } }
            }
            if (servers.size > SERVER_VISIBLE_ROWS) {
                ServerScrollThumb(scroll, servers.size, Modifier.align(Alignment.CenterEnd))
            }
        }
    }
}

/** 一条服务器：主标题是去掉 scheme 的地址（`ServerCfg.name`），副标题是账号 */
@Composable
private fun ServerRow(cfg: ServerCfg, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .height(SERVER_ROW_HEIGHT)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            cfg.name.ifBlank { cfg.url },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "账号 ${cfg.username.ifBlank { "—" }}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 手搓细滚动条（不引 M3 的 VerticalScrollbar，省得跟版本较劲）：滑块高度按"可见行/总行"算 */
@Composable
private fun ServerScrollThumb(scroll: ScrollState, totalRows: Int, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier
            .width(10.dp)
            .fillMaxHeight()
            .padding(vertical = 6.dp, horizontal = 3.dp),
    ) {
        val thumbHeight = maxHeight * (SERVER_VISIBLE_ROWS.toFloat() / totalRows).coerceIn(0.15f, 1f)
        val progress = if (scroll.maxValue > 0) scroll.value.toFloat() / scroll.maxValue else 0f
        Box(
            Modifier
                .fillMaxWidth()
                .height(thumbHeight)
                .offset(y = (maxHeight - thumbHeight) * progress)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)),
        )
    }
}
