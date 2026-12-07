package com.wgaham.fndanmaku.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wgaham.fndanmaku.data.danmu.AnimeItem
import com.wgaham.fndanmaku.data.danmu.BangumiEpisode
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.ui.component.LoadingSpinner
import com.wgaham.fndanmaku.ui.component.PosterImage
import com.wgaham.fndanmaku.ui.component.SeekBar
import com.wgaham.fndanmaku.player.Anime4kPreset
import com.wgaham.fndanmaku.player.MpvController
import com.wgaham.fndanmaku.player.MpvTrack
import com.wgaham.fndanmaku.player.MpvView
import com.wgaham.fndanmaku.player.StatAction
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun PlayerScreen(
    vm: PlayerViewModel,
    controller: MpvController,
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // 自绘弹幕层：整集复用同一个 View，规划结果变化只换 entries
    val danmakuView = remember { DanmakuView(context) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showSpeed by remember { mutableStateOf(false) }
    var showEpisodes by remember { mutableStateOf(false) }
    var showDanmu by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    // 只记面板类型（"audio"/"sub"），轨道列表在展开处从 state.tracks 实时取——
    // 早先这里存的是打开那一刻的 List 快照，改成"切轨不关面板"后选中态就再也不会刷新（2026-11-11）
    var showTracks by remember { mutableStateOf<String?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    var showAnime4k by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Float?>(null) }

    // 唤出控件 N 秒后自动隐藏（播放中、暂停中都一样，2026-11-03 用户要求统一）。
    // 暂停时不再常显——原来那条"暂停就保持显示"的规则去掉了，暂停画面同样只留视频，点一下再叫出来。
    // 锁定时用 LOCK_PILL_HIDE_MS(2s)，其余用 CONTROLS_HIDE_MS(3s)，分开是为了能单独调。
    //
    // 浮窗打开**不影响**控件自动隐藏（2026-11-03 用户要求）：面板自己是一层全屏遮罩，
    // 控件到点就收，关掉面板也不会重新计时——想看控件再点一下画面即可。
    LaunchedEffect(controlsVisible, locked) {
        if (!controlsVisible) return@LaunchedEffect
        delay(if (locked) LOCK_PILL_HIDE_MS else CONTROLS_HIDE_MS)
        controlsVisible = false
    }

    // 续播提示卡（2026-11-09）：起播即出现，3s 后自动收；点「从头开始」立刻收并回 0 秒。
    // 计时放在 UI 侧而不是 VM 里，是因为这条提示纯属一次性视觉反馈，不该影响播放状态机。
    LaunchedEffect(state.resumeFrom) {
        if (state.resumeFrom <= 0f) return@LaunchedEffect
        delay(RESUME_HINT_MS)
        vm.dismissResumeHint()
    }

    // 长按倍速前的倍速：非 null = 正在临时加速，松手还原成这个值
    var speedBeforeBoost by remember { mutableStateOf<Float?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx -> MpvView(ctx).also { it.controller = controller } },
            modifier = Modifier.fillMaxSize(),
        )

        // 弹幕画在视频之上、控件之下
        AndroidView(
            factory = { danmakuView },
            update = { view ->
                view.entries = state.danmuPlan
                view.fontSize = state.danmuFontSize
                view.opacity = state.danmuOpacity
                view.danmakuVisible = state.danmuEnabled
            },
            modifier = Modifier.fillMaxSize(),
        )
        // 只是把最新时钟喂给弹幕层（内部只改几个 float，不会回写状态），用 SideEffect 就够了。
        // 原来挂 LaunchedEffect(state.position, ...)：position 每 200ms 变一次，等于每 200ms
        // 取消并重建一个协程，纯属白开销（2026-11-17）。
        SideEffect {
            danmakuView.submit(state.position, state.paused, state.speed)
        }

        // 手势层（C7）：压在视频+弹幕之上、控件层之下。控件里的按钮/进度条先命中，
        // 空白处才落到这里——所以下面控件的点击行为完全不受影响。
        PlayerGestureLayer(
            gesturesEnabled = !locked,
            position = state.position,
            duration = state.duration,
            onTap = {
                // 未锁定：点屏幕开关整个控件层。
                // 已锁定（2026-11-02 需求 4）：控件层本来就不显示，这一点只负责叫出/收起「解锁」胶囊。
                controlsVisible = !controlsVisible
            },
            onDoubleTap = { vm.togglePlay() },
            onSeekPreview = { dragging = it },
            onSeekCommit = { vm.seekTo(it) },
            onBoost = { active ->
                if (active) {
                    if (speedBeforeBoost == null) {
                        speedBeforeBoost = state.speed
                        vm.setSpeed(2f)
                    }
                } else {
                    speedBeforeBoost?.let { vm.setSpeed(it) }
                    speedBeforeBoost = null
                }
            },
        )

        if (state.loading) {
            LoadingSpinner(Modifier.align(Alignment.Center), size = 36.dp, strokeWidth = 3.dp)
        }
        state.error?.let { msg ->
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(msg, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onBack) { Text("返回") }
            }
        }

        AnimatedVisibility(visible = controlsVisible && !locked, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                // 顶部：返回 + 标题（对齐参考图：番剧名 · 第 N 集 · 单集标题）
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                        .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "←",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.clickable(onClick = onBack).padding(12.dp),
                    )
                    Text(
                        state.title,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Anime4K 入口（2026-12-07）：放在「ⓘ」左侧，和它在同一行。
                    // 只在设置里开了全局开关时才出现——那条链路要求 Vulkan + copy 解码，
                    // 开关没开时露出来等于给一个点了没反应的按钮。
                    if (state.anime4kEnabled) {
                        Text(
                            "Anime4K",
                            // 和其他顶栏/底栏文字按钮保持同一档白（2026-12-08 用户要求），
                            // 当前是否生效靠面板里的勾表示，不靠按钮变色
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showAnime4k = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    // 播放信息入口：和标题、退出键同一行（2026-11-03 需求）
                    Text(
                        "ⓘ",
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showInfo = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                Spacer(Modifier.weight(1f))

                // 底部控制区
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                        // 底部 24dp：系统手势条会吃掉最底下的一条，不能让按钮贴着屏幕边缘
                        .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                ) {
                    Text(
                        "${fmt((dragging ?: state.position).toDouble())}/${fmt(state.duration.toDouble())}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    // 时间文字和进度条之间留一口气：SeekBar 的触摸区有 32dp 高，
                    // 但可见轨道在中间，不加间距会贴着文字底边（2026-11-02 用户反馈，6dp → 26dp）
                    Spacer(Modifier.height(SEEK_BAR_TOP_GAP))
                    SeekBar(
                        position = state.position,
                        duration = state.duration,
                        onPreview = { dragging = it },
                        onSeek = { vm.seekTo(it) },
                    )
                    // 参考图布局：左侧 播放/暂停 + 下一集，右侧 选集 / 倍速 / 音轨 / 字幕
                    //
                    // 右侧按钮的内边距**随行宽动态收紧**（2026-11-05 用户反馈：只有屏幕更大的手机才显得
                    // 一排按钮之间空得太宽，本机原来的 20dp 净间距正合适）。基线 830dp：到这个宽度
                    // 内边距 ≈ 9dp（净间距 18dp，就是本机原来的观感），再宽才按**平方比例**收（超线性：
                    // 屏越宽，多出来的空白越不该摊到按钮间距上），下限 5dp 保证相邻点击区还分得开。
                    // 相邻两按钮的净间距 = 2 × 内边距。本机 873dp → 9dp；950dp → 7.6dp；1050dp → 6.2dp。
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val w = maxWidth.value.coerceAtLeast(1f)
                        val shrink = if (w <= LABEL_PAD_BASELINE_DP) 1f else {
                            val r = LABEL_PAD_BASELINE_DP / w
                            (r * r).coerceIn(LABEL_PAD_MIN_FACTOR, 1f)
                        }
                        val labelPad = (LABEL_PAD_BASE * shrink).coerceAtLeast(LABEL_PAD_MIN)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayPauseButton(paused = state.paused) { vm.togglePlay() }
                            NextButton(enabled = state.hasNext) { vm.next() }
                            Spacer(Modifier.weight(1f))
                            BottomLabel(if (state.danmuEnabled) "弹幕" else "弹幕关", labelPad) { showDanmu = true }
                            if (state.episodes.isNotEmpty()) {
                                BottomLabel("选集", labelPad) { showEpisodes = true }
                            }
                            BottomLabel("${trimSpeed(state.speed)}X", labelPad) { showSpeed = true }
                            BottomLabel("音轨", labelPad) { showTracks = "audio" }
                            BottomLabel("字幕", labelPad) { showTracks = "sub" }
                            // 「填满/适应」已删除（2026-11-03）：番剧 ASS 字幕按 1080 高度定位，
                            // 填满会裁掉上下画面，字幕直接看不见——固定按屏幕自适应
                        }
                    }
                }
            }
        }

        // 右侧胶囊：未锁时是「锁定」，锁定后是「解锁」。
        //
        // 需求 3（2026-11-02）：这一块必须声明在所有浮窗（弹幕 / 倍速 / 音轨 / 选集 / 手动匹配）**之前**。
        // Compose 的 Box 按声明顺序叠放，后声明的画在上层——之前胶囊排在弹幕浮窗后面，
        // 于是弹幕面板被「锁定」胶囊压住了一角（遮罩也盖不住它）。
        // 现在胶囊在下、浮窗在上，浮窗才像一块完整的遮罩层。
        //
        // 需求 4（2026-11-02）：显示条件从 `locked || controlsVisible` 收成只看 controlsVisible。
        // 之前 locked 时这个条件恒为 true，解锁胶囊永远不会消失——这正是用户报的现象。
        // 现在 controlsVisible 统一表示"胶囊要不要露出来"：锁上后立刻收起，点屏幕叫出来，4s 后再收
        // （计时见上面 LaunchedEffect：播放/暂停一视同仁）。
        if (controlsVisible) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .size(LOCK_BUTTON_SIZE)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable {
                        // 锁上：控件层立刻收起，只留这颗圆形按钮，按钮按 LOCK_PILL_HIDE_MS 自动消失；
                        // 解锁：控件层立刻回来。播放不暂停、方向不改。
                        // 2026-11-02 用户要求：点击后先看到图标，再自动隐藏——所以这里不直接把
                        // controlsVisible 置 false，交给上面的计时器收。
                        locked = !locked
                        controlsVisible = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                // 图标表达"当前状态"：现在没锁 → 画一把开着的锁（点了就锁上）；
                // 现在锁着 → 画一把合上的锁（点了就解锁）。这是用户指定的语义。
                LockIcon(
                    locked = locked,
                    // 锁体是实心、锁梁是细线，几何居中看着会偏下，往上补偿一点（2026-11-02 用户反馈）
                    modifier = Modifier.size(LOCK_ICON_SIZE).offset(y = LOCK_ICON_LIFT),
                )
            }
        }

        // 播放信息浮窗（2026-11-03）：内容实时从 mpv 属性读，见 MpvController.stats()
        if (showInfo) {
            InfoPanel(
                vm = vm,
                hwdecMode = state.hwdecMode,
                hwdecSwitchable = !state.anime4kEnabled,
                onDismiss = { showInfo = false },
            )
        }

        // Anime4K 预设浮窗（2026-12-07）：切换即时生效，只改着色器链
        if (showAnime4k) {
            Anime4kPanel(state = state, vm = vm, onDismiss = { showAnime4k = false })
        }

        // 弹幕面板（D6/D7/设置）：同样是同一 window 内的右侧浮层
        if (showDanmu) {
            DanmuPanel(
                state = state,
                vm = vm,
                onDismiss = { showDanmu = false },
            )
        }

        // 手动匹配浮层（D3）：整屏覆盖，从播放页直接搜番剧 → 选集
        state.manual?.let { manual ->
            ManualMatchOverlay(
                manual = manual,
                onKeyword = vm::onManualKeyword,
                onSearch = vm::searchManual,
                onPickAnime = vm::selectManualAnime,
                onPickEpisode = vm::applyManualEpisode,
                onBack = {
                    if (manual.selected != null) vm.selectManualAnimeBack() else vm.closeManual()
                },
                onClose = vm::closeManual,
            )
        }

        // 倍速浮窗（与弹幕/选集同一样式）
        if (showSpeed) {
            SpeedPanel(
                current = state.speed,
                onDismiss = { showSpeed = false },
                onPick = {
                    vm.setSpeed(it)
                    showSpeed = false
                },
            )
        }

        // 音轨 / 字幕浮窗：轨道列表每次都从 state.tracks 现取，选中态随 mpv 属性实时刷新
        showTracks?.let { type ->
            TrackPanel(
                type = type,
                tracks = state.tracks.filter { it.type == type },
                state = state,
                vm = vm,
                // 外挂字幕的加载结果只对字幕面板有意义（载入中 / 2 条 / 失败）
                note = if (type == "sub") state.subtitleNote else "",
                onDismiss = { showTracks = null },
                onPick = { id ->
                    // 切轨后**不关面板**（2026-11-11 用户要求）：方便看选中态、接着调字幕参数，
                    // 不满意还可以马上换回来；关面板走浮窗自己的「×」或点左侧遮罩
                    if (type == "audio") vm.selectAudio(id) else vm.selectSubtitle(id)
                },
            )
        }


        // 选集浮窗（C9）：右侧浮层，和控件同属一个 window，不会被 mpv 的 SurfaceView 盖住
        if (showEpisodes) {
            EpisodePanel(
                state = state,
                onDismiss = { showEpisodes = false },
                onRefresh = vm::refreshEpisodes,
                onSelect = { guid ->
                    showEpisodes = false
                    vm.playEpisode(guid)
                },
            )
        }

        // 自动连播（C6）：倒计时卡片压在控件层之上，不吃触摸（只有两个按钮可点）
        if (state.autoNextIn > 0) {
            AutoNextCard(
                countdown = state.autoNextIn,
                nextLabel = state.episodes.getOrNull(state.currentIndex + 1)?.let { ep ->
                    if (ep.episode_number > 0) "第 ${ep.episode_number} 集" else "下一集"
                }.orEmpty(),
                onCancel = vm::cancelAutoNext,
                onPlayNow = {
                    vm.cancelAutoNext()
                    vm.next()
                },
            )
        }

        // 续播提示（2026-11-09）：左下角「从 mm:ss 继续播放」+「从头开始」，3s 后自己消失。
        // 和右下角自动连播卡同一套内边距/字号，两张卡高度一致；默认不吃触摸（只有按钮可点）。
        if (state.resumeFrom > 0f) {
            ResumeCard(
                fromSec = state.resumeFrom,
                onRestart = vm::restartFromStart,
            )
        }
    }
}

/**
 * 自动连播倒计时卡（C6）：右下角一小块，5 秒后自动换下一集，「取消」即停。
 * 不居中是有意的——播完最后一帧还留在画面上，居中会糊住画面主体。
 */
@Composable
private fun AutoNextCard(
    countdown: Int,
    nextLabel: String,
    onCancel: () -> Unit,
    onPlayNow: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
        Column(
            Modifier
                // 抬高到底栏之上，避免和播放/选集那排按钮重叠
                .padding(end = 24.dp, bottom = 96.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.82f))
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                if (nextLabel.isBlank()) "$countdown 秒后自动播放下一集" else "$countdown 秒后自动播放$nextLabel",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
            )
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PanelAction("取消", onCancel)
                Spacer(Modifier.width(10.dp))
                PanelAction("立即播放", onPlayNow)
            }
        }
    }
}

/**
 * 续播提示卡（2026-11-09）：「从 12:34 继续播放」+「从头开始」同一行，左下角，3s 后自动消失。
 *
 * 时间文案直接用底部进度条的 [fmt]（`12:34` / `1:02:03`，小时不补零）——
 * 用户见过的剧集不存在 10 小时以上的单集，不必为四位小时留位。
 * 内边距与卡片底色沿用自动连播卡的观感，但**只有一行**，所以比右下角那张矮（2026-11-09 用户要求同一行）。
 */
@Composable
private fun ResumeCard(fromSec: Float, onRestart: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
        Row(
            Modifier
                // 与自动连播卡同一条基线（抬高到控件栏之上，避免和播放/选集那排按钮重叠）
                .padding(start = 24.dp, bottom = 96.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.82f))
                // 按钮自带 10dp 横向内边距，右侧只补 8dp，否则右边空得比左边多
                .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "从 ${fmt(fromSec.toDouble())} 继续播放",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
            )
            PanelAction("从头开始", onRestart)
        }
    }
}

/**
 * 选集浮窗（C9）：对齐 `docs/ui/选集界面.jpg` 的右侧浮层——
 * 缩略图 + 集号标题 + 时长，右侧尾部标该集状态（2026-12-01）：
 *
 * - 当前集 → 「播放中」（主色）
 * - 有进度 → 「已看 45%」
 * - 手动标过 → 「已观看」
 * - 其余   → 「未观看」
 *
 * 状态文字与「播放中」共用同一个位置（时长右侧），所以底部这一行永远只有"时长 + 状态"两段，
 * 不会因为多一列而挤掉标题。详见 [episodeStatusLabel]。
 */
@Composable
private fun EpisodePanel(
    state: PlayerUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
) {
    // 每次打开浮窗都重拉一次本季集列表（2026-12-01 用户要求）。
    // 本地快照的 ts/watched 会过期（连播几集后"上一集"还显示未观看），内网请求几十毫秒，
    // 直接以服务端为准最省心。key 用 Unit：浮窗关掉就离开组合，下次打开必然重跑。
    LaunchedEffect(Unit) { onRefresh() }

    // 打开浮窗时把"当前播放集"滚到视口正中（2026-11-05 用户要求）。
    // 先 scrollToItem 保证它在视口内，等一帧量到真实行高，再补一个居中偏移——
    // 行高随标题一行/两行变化，写死高度算不准。
    val listState = rememberLazyListState()
    LaunchedEffect(state.currentIndex, state.episodes.size) {
        val idx = state.currentIndex
        if (idx < 0 || state.episodes.isEmpty()) return@LaunchedEffect
        listState.scrollToItem(idx)
        withFrameNanos { }
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx } ?: return@LaunchedEffect
        val viewport = listState.layoutInfo.viewportSize.height
        // 目标是让当前集的顶边落在 (视口高 - 行高)/2 处。scrollBy 正值 = 内容往上走，
        // 所以偏移量是「当前顶边 - 目标顶边」（写反了会把当前集顶出屏幕，2026-11-05 踩过）
        val desiredTop = (viewport - info.size) / 2
        val delta = info.offset - desiredTop
        if (delta != 0) listState.scrollBy(delta.toFloat())
    }

    SidePanel(title = state.seriesTitle.ifBlank { "选集" }, onDismiss = onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(state.episodes) { index, ep ->
                val current = index == state.currentIndex
                EpisodeRow(
                    number = ep.episode_number.takeIf { it > 0 } ?: (index + 1),
                    title = ep.title.ifBlank { "第 ${index + 1} 集" },
                    poster = ep.poster,
                    duration = ep.duration,
                    current = current,
                    // 「播放中」占用同一个位置：当前集正在播，它的进度条就在屏幕上，不需要再写百分比
                    status = if (current) "播放中" else episodeStatusLabel(ep),
                    statusColor = when {
                        current -> MaterialTheme.colorScheme.primary
                        // 有进度是这行里最有用的信息，比"已观看/未观看"亮一档
                        ep.watched != 1 && ep.ts > 0 && ep.duration > 0 -> Color.White.copy(alpha = 0.75f)
                        ep.watched == 1 -> Color.White.copy(alpha = 0.55f)
                        else -> Color.White.copy(alpha = 0.45f)
                    },
                    onClick = { onSelect(ep.guid) },
                )
            }
        }
    }
}

/**
 * 选集浮窗里每集的状态文案（2026-12-01）。
 *
 * 优先级：**已观看 > 有进度 > 未观看**。
 * - `watched == 1` → 「已观看」（服务端手动标记的，且标记时 `ts` 已被清零）
 * - `ts > 0` 且有 `duration` → 「已看 45%」，四舍五入取整（`ts/duration`）
 * - 其余 → 「未观看」
 *
 * 数据来自进入播放页时拉的那份 `episode/list`，播放期间不会变（当前集显示「播放中」，不看这个）。
 */
private fun episodeStatusLabel(ep: PlayListItem): String {
    if (ep.watched == 1) return "已观看"
    val dur = ep.duration
    if (ep.ts > 0 && dur > 0) {
        val pct = ((ep.ts / dur) * 100).roundToInt().coerceIn(0, 100)
        return "已看 $pct%"
    }
    return "未观看"
}

@Composable
private fun EpisodeRow(
    number: Int,
    title: String,
    poster: String,
    duration: Double,
    current: Boolean,
    status: String,
    statusColor: Color,
    onClick: () -> Unit,
) {
    val titleColor = if (current) MaterialTheme.colorScheme.primary else Color.White
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        PosterImage(
            poster = poster,
            modifier = Modifier
                .width(96.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp)),
        )
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(
                "${number.toString().padStart(2, '0')}. $title",
                style = MaterialTheme.typography.bodyMedium,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(
                    fmt(duration),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.6f),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    maxLines = 1,
                )
            }
        }
    }
}


/**
 * 播放信息浮窗：解码方式、容器、文件大小、视频/音频/字幕参数、丢弃帧等。
 *
 * 打开期间每 [INFO_REFRESH_MS] 秒重新读一次 mpv 属性（2026-11-14 用户要求）——丢帧、缓存时长、
 * 解码方式这些都会随播放变化，原来只在打开那一刻取快照，看的是过期数据。
 * 面板只在显示时才组合，所以这个循环跟着开关自动开始/停止，关掉后不再有任何读取开销。
 * 拿不到的属性在 `stats()` 里就被过滤掉了，所以这里不需要判空。
 */
@Composable
private fun InfoPanel(
    vm: PlayerViewModel,
    hwdecMode: HwdecMode,
    hwdecSwitchable: Boolean,
    onDismiss: () -> Unit,
) {
    var stats by remember { mutableStateOf(vm.stats()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(INFO_REFRESH_MS)
            // `stats()` 一次要读几十个 mpv 属性（同步 JNI），别占着主线程做（2026-11-17）
            stats = withContext(Dispatchers.Default) { vm.stats() }
        }
    }
    // 切解码档位要立刻反映，不能等到下一轮 5 秒定时（2026-12-02 用户反馈"点了信息不变"）。
    // 延后 [HWDEC_SETTLE_MS] 再读：`video-reload` 期间解码器正在重建，`hwdec-current`
    // 会短暂为空或还是旧值，立刻读反而显示错的档位。
    LaunchedEffect(hwdecMode) {
        delay(HWDEC_SETTLE_MS)
        stats = withContext(Dispatchers.Default) { vm.stats() }
    }
    SidePanel("播放信息", onDismiss = onDismiss) {
        if (stats.isEmpty()) {
            Text(
                "还没有可读的播放信息（视频未完成解码时打开这个面板可能出现）",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 8.dp),
            )
            return@SidePanel
        }
        LazyColumn(Modifier.fillMaxSize()) {
            stats.forEach { section ->
                item(key = "sec-${section.title}") { SectionDivider(section.title) }
                // 给每行稳定 key（2026-11-14）：5s 刷新时若有行临时消失/出现（如「缓存时长」读到 0），
                // 索引 key 会让下面所有行整体挪一格、看起来像"自己跳了一下"。用 key 后滚动锚点跟着行身份走。
                itemsIndexed(
                    section.rows,
                    key = { _, row -> "${section.title}/${row.label}" },
                ) { _, row ->
                    // 「解码方式」这一行可点：按当前实际档位降一级（硬解码+ → 硬解码 → 软解码 → 回硬解码+）
                    // 其余行 action 为 null，不加点击也不加胶囊，保持原来的纯展示。
                    // Anime4K 开着时（`hwdecSwitchable = false`）不提供切换：那条链路后端是 Vulkan，
                    // 切回 direct 会直接失败，留着入口只会让人把画面搞黑。
                    val action = row.action?.takeIf { hwdecSwitchable }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (action == null) Modifier
                                else Modifier.clickable {
                                    if (action == StatAction.CYCLE_HWDEC) vm.cycleHwdec()
                                },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            row.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.width(84.dp),
                        )
                        Text(
                            row.value,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                        )
                        // 常驻胶囊：不做"长按/隐藏入口"，否则没人知道这行能点
                        if (action != null) {
                            Text(
                                "切换解码",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/**
 * 弹幕面板（D6 校准 / D7 失败提示与重试 / §6.6 设置）：右侧浮层，开关即时生效，
 * 其余改动（字号/透明度/区域/密度/顶底开关/校准）重算一次弹幕计划即可。
 */
@Composable
private fun DanmuPanel(
    state: PlayerUiState,
    vm: PlayerViewModel,
    onDismiss: () -> Unit,
) {
    SidePanel(title = "弹幕", onDismiss = onDismiss) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("显示弹幕", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.danmuEnabled, onCheckedChange = vm::setDanmuEnabled)
            }
            // 匹配结果说明（2026-11-05）：两行——第一行「第N季 第M集 · 命中来源」，
            // 第二行「弹弹play 的剧名 / 集名」，用于人工核对有没有挂错番、挂错集。
            // 不再显示条数/丢弃数/规划耗时（那些对排查匹配正确性没帮助）。
            Text(
                if (state.danmuLoading) "匹配中…" else state.danmuStatus.ifBlank { "尚未匹配" },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f),
                lineHeight = 16.sp,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Row {
                PanelAction("手动匹配") { vm.openManual() }
                PanelAction("重新匹配") { vm.retryDanmu() }
            }

            // 字号 / 透明度 / 校准（2026-11-03）：全部改用与字幕浮窗「字幕调整」同一套 AdjustRow
            // （一行「标题 － 数值 ＋ [归零]」）。原来字号/校准各占一个分区标题 + 一排裸按钮、
            // 透明度是滑杆，同一块右滑浮窗里三套排法，用户要求统一。
            SectionDivider("弹幕调整")
            AdjustRow(
                title = "字号",
                value = state.danmuFontSize.toString(),
                onLeft = { vm.updateStyle(fontSize = (state.danmuFontSize - FONT_STEP).coerceIn(FONT_RANGE)) },
                onRight = { vm.updateStyle(fontSize = (state.danmuFontSize + FONT_STEP).coerceIn(FONT_RANGE)) },
            )
            // 透明度按 5% 一档：最低 20%（再低基本看不清）、最高 100%。点击即重算，没有"松手"这一步。
            // 老版本滑杆存的是任意值（比如 0.63），先吸附到最近的 5% 网格上，否则 ±5 永远落在非整数档。
            val opacityPct = ((((state.danmuOpacity * 100).roundToInt() + OPACITY_STEP_PCT / 2) /
                OPACITY_STEP_PCT) * OPACITY_STEP_PCT).coerceIn(OPACITY_MIN_PCT, 100)
            AdjustRow(
                title = "透明度",
                value = "$opacityPct%",
                onLeft = { vm.updateStyle(opacity = (opacityPct - OPACITY_STEP_PCT).coerceIn(OPACITY_MIN_PCT, 100) / 100f) },
                onRight = { vm.updateStyle(opacity = (opacityPct + OPACITY_STEP_PCT).coerceIn(OPACITY_MIN_PCT, 100) / 100f) },
            )
            // 弹幕校准：`danmuShift` 越大弹幕越**早**出现（规划里 `timeSec - shift`，见 DanmakuPlanner）。
            // 摆位和字幕「偏移」统一成 左「延后」/ 右「提前」（2026-12-02 用户要求按字面对齐，不管底层符号）。
            AdjustRow(
                title = "校准",
                value = shiftText(state.danmuShift, positiveMeansEarlier = true),
                valueWidth = 68.dp,
                onLeft = { vm.adjustShift(-SHIFT_STEP) },
                onRight = { vm.adjustShift(SHIFT_STEP) },
                leftLabel = "延后",
                rightLabel = "提前",
                trailing = { PanelAction("归零") { vm.resetShift() } },
            )

            // 顶部 / 底部固定弹幕各自独立开关（改完重转一次即可）
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("顶部弹幕", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.danmuTop, onCheckedChange = { vm.updateStyle(top = it) })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("底部弹幕", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.danmuBottom, onCheckedChange = { vm.updateStyle(bottom = it) })
            }

            SectionDivider("显示区域")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.25f to "25%", 0.5f to "50%", 0.75f to "75%", 1f to "100%").forEach { (v, label) ->
                    PanelChip(label, state.danmuArea == v) { vm.updateStyle(area = v) }
                }
            }

            SectionDivider("同屏密度 ${state.danmuDensity} 条")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 50).forEach { d ->
                    PanelChip("$d", state.danmuDensity == d) { vm.updateStyle(density = d) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * 播放页所有右侧浮窗的统一外壳：左侧遮罩点一下关闭，右侧固定宽度 + 半透明底。
 * 选集 / 弹幕 / 倍速 / 音轨字幕都复用它，保证观感一致（2026-11-01 用户要求）。
 */
@Composable
private fun SidePanel(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
        )
        Column(
            Modifier
                .width(PANEL_WIDTH)
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.86f))
                .systemBarsPadding()
                .padding(horizontal = 14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "✕",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.clickable(onClick = onDismiss).padding(8.dp),
                )
            }
            content()
        }
    }
}

/** 浮窗里的一行选择项：选中用主色 + ✓ */
@Composable
private fun SideRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Text("✓", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Anime4K 预设浮窗（2026-12-07）。
 *
 * 为什么用单选面板而不是"点一下循环"：5 个状态循环点最多要按 4 次，而且看不到有哪些选项、
 * 也看不出当前是哪个。面板一次摊开，每行带一句适用场景。
 *
 * 切换只写 `glsl-shaders`（mpv 运行时属性），**不重建 demuxer**，所以即时生效、不断流。
 * 4K 及以上整片过滤镜：Anime4K 的前提是"低分辨率片源放大"，2160p 上纯浪费算力还可能掉帧。
 */
@Composable
private fun Anime4kPanel(state: PlayerUiState, vm: PlayerViewModel, onDismiss: () -> Unit) {
    // 不可用原因由 ViewModel 按 `play/info` 的 video_stream 判定（4K / Hi10P），
    // 这里不再去读 mpv 属性——合成期调 JNI 在主线程上，卡一下就是全界面冻结
    val skip = state.anime4kSkipReason
    SidePanel(title = "Anime4K 预设", onDismiss = onDismiss) {
        Anime4kPreset.entries.forEach { preset ->
            Anime4kRow(
                preset = preset,
                selected = state.anime4kPreset == preset,
                enabled = skip == null,
                onClick = { vm.setAnime4kPreset(preset) },
            )
        }
        if (skip != null) {
            Text(
                skip,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        // 说清"解码方式改不了"：开了这个开关就走 copy + Vulkan，信息浮窗里的「切换解码」
        // 也被隐藏了，不提一句用户会以为那是 bug
        Text(
            "为保证放大效果，解码方式已固定，不能切换",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
    }
}

/** 预设一行：主名 + 一句说明，选中打勾 */
@Composable
private fun Anime4kRow(
    preset: Anime4kPreset,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                preset.label,
                style = MaterialTheme.typography.bodyLarge,
                color = when {
                    !enabled -> Color.White.copy(alpha = 0.35f)
                    selected -> MaterialTheme.colorScheme.primary
                    else -> Color.White
                },
            )
            Text(
                preset.desc,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = if (enabled) 0.5f else 0.28f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (selected) {
            Text("✓", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 倍速浮窗 */
@Composable
private fun SpeedPanel(current: Float, onDismiss: () -> Unit, onPick: (Float) -> Unit) {
    SidePanel(title = "播放速度", onDismiss = onDismiss) {
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(PlayerViewModel.SPEEDS) { _, s ->
                SideRow(text = "${trimSpeed(s)}x", selected = s == current) { onPick(s) }
            }
        }
    }
}

/** 音轨 / 字幕浮窗（字幕额外给一个「关闭字幕」，顶部显示外挂字幕的加载状态） */
@Composable
private fun TrackPanel(
    type: String,
    tracks: List<MpvTrack>,
    state: PlayerUiState,
    vm: PlayerViewModel,
    note: String,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    SidePanel(title = if (type == "audio") "音轨" else "字幕", onDismiss = onDismiss) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (note.isNotBlank()) {
                item {
                    Text(
                        note,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                }
            }
            if (tracks.isEmpty()) {
                item {
                    Text(
                        "没有可选轨道",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }
            itemsIndexed(tracks) { _, track ->
                SideRow(
                    text = track.title.ifBlank { track.lang.ifBlank { "轨道 ${track.id}" } },
                    selected = track.selected,
                ) { onPick(track.id) }
            }
            if (type == "sub") {
                item {
                    SideRow(text = "关闭字幕", selected = tracks.none { it.selected }) { onPick(0) }
                }
                item { SubtitleAdjustSection(state = state, tracks = tracks, vm = vm) }
            }
        }
    }
}

/**
 * 字幕调整区（2026-11-02）：字号 / 上下位置 / 时间偏移。
 *
 * 三项都是 mpv 运行时属性，点一下立刻生效，不用重载字幕：
 * - 字号走 `sub-scale`（SRT 与 ASS 都生效；ASS 只能整体缩放，样式和定位仍是脚本的）
 * - 位置走 `sub-pos`（纯文本字幕才有意义；ASS 的位置由脚本 `\pos`/`MarginV` 决定，
 *   强行覆盖会把 OP/ED 那种定位字幕全打乱）
 * - 偏移走 `sub-delay`（SRT/ASS 都生效，且和排版无关，最安全的一项）
 *
 * **2026-11-11 改（用户要求）**：
 * - 没有选中任何字幕轨（含"关闭字幕"、整片无字幕轨）时三项全部置灰——调整了也没有任何画面变化
 * - 选中 ASS/SSA 轨时只把「位置」置灰，**不加任何说明文字**（灰掉本身就是提示）
 */
@Composable
private fun SubtitleAdjustSection(
    state: PlayerUiState,
    tracks: List<MpvTrack>,
    vm: PlayerViewModel,
) {
    val selected = tracks.firstOrNull { it.selected }
    val selectedCodec = selected?.codec.orEmpty().lowercase()
    val isAss = selectedCodec.contains("ass") || selectedCodec.contains("ssa")
    // 无字幕轨 / 选了「关闭字幕」都算 false
    val hasSub = selected != null

    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        SectionDivider("字幕调整")
        AdjustRow(
            title = "字号",
            value = "${(state.subScale * 100).roundToInt()}%",
            enabled = hasSub,
            onLeft = { vm.adjustSubScale(-SUB_SCALE_STEP) },
            onRight = { vm.adjustSubScale(SUB_SCALE_STEP) },
        )
        AdjustRow(
            title = "位置",
            value = state.subPos.roundToInt().toString(),
            enabled = hasSub && !isAss,
            onLeft = { vm.adjustSubPos(-SUB_POS_STEP) },
            onRight = { vm.adjustSubPos(SUB_POS_STEP) },
        )
        // 字幕偏移走 mpv `sub-delay`：**正值 = 字幕延后**（mpv 手册 "Delays subtitles by <sec>"）。
        // 摆位和弹幕校准统一成 左「延后」/ 右「提前」，用户按字面理解就行，不用管底层符号——
        // 这里两个方向的正负号与弹幕那条正好相反（2026-12-02 用户明确要求只对齐语义位置）。
        AdjustRow(
            title = "偏移",
            value = shiftText(state.subDelay, positiveMeansEarlier = false),
            valueWidth = 68.dp,
            enabled = hasSub,
            onLeft = { vm.adjustSubDelay(SUB_DELAY_STEP) },
            onRight = { vm.adjustSubDelay(-SUB_DELAY_STEP) },
            leftLabel = "延后",
            rightLabel = "提前",
            trailing = { PanelAction("归零") { vm.resetSubDelay() } },
        )
    }
}

/**
 * 时间轴偏移的读数（2026-12-02）：显示 `提前0.5s` / `延后0.5s`，不再用正负号。
 *
 * [positiveMeansEarlier] 是因为两边底层符号相反：弹幕 `shift` 越大越**提前**
 * （规划里 `timeSec - shift`），字幕 `sub-delay` 越大越**延后**（mpv 语义）。
 * 直接写"提前/延后"就不用让人猜"这个 + 是哪个方向"。不足半档（<0.05s）按 0 显示。
 */
private fun shiftText(sec: Float, positiveMeansEarlier: Boolean): String {
    if (abs(sec) < 0.05f) return "0.0s"
    val earlier = if (positiveMeansEarlier) sec > 0 else sec < 0
    return (if (earlier) "提前" else "延后") + "%.1fs".format(abs(sec))
}

/**
 * 一行「标题 [左按钮] 数值 [右按钮] [附加按钮]」。
 *
 * 按钮文案可换：字号/透明度/位置是纯增减，用 `－/＋`；时间轴校准用**「提前 / 延后」**
 * （2026-12-02），因为弹幕和字幕的正负号方向相反（见两处调用点的注释），
 * 直接用符号会让人猜"这个 + 到底是提前还是延后"。
 */
@Composable
private fun AdjustRow(
    title: String,
    value: String,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    leftLabel: String = "－",
    rightLabel: String = "＋",
    valueWidth: Dp = 56.dp,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = if (enabled) 0.85f else 0.35f),
            // 52dp 而不是 40dp：弹幕面板有「透明度」这种三字标题，40dp 放不下会折行（2026-11-03）
            maxLines = 1,
            modifier = Modifier.width(52.dp),
        )
        if (enabled) {
            PanelAction(leftLabel, onLeft)
        } else {
            GreyDash()
        }
        Text(
            value,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = if (enabled) 1f else 0.4f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(valueWidth),
        )
        if (enabled) {
            PanelAction(rightLabel, onRight)
        } else {
            GreyDash()
        }
        // 置灰时连附加按钮（如「归零」）一起藏掉，否则会出现"加号灰了、归零还能点"的怪状态
        if (enabled && trailing != null) trailing()
    }
}

/** 置灰行里代替 ± 按钮的占位符（保持左右宽度一致，不然数字会左右跳） */
@Composable
private fun GreyDash() {
    Text(
        "—",
        style = MaterialTheme.typography.labelLarge,
        color = Color.White.copy(alpha = 0.3f),
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun SectionDivider(title: String) {
    HorizontalDivider(
        Modifier.padding(top = 12.dp, bottom = 6.dp),
        color = Color.White.copy(alpha = 0.12f),
    )
    Text(title, style = MaterialTheme.typography.labelMedium, color = Color.White, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun PanelAction(text: String, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun PanelChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) Color.Black else Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** 手动匹配浮层（D3）：搜索番剧 → 选一集 → 写映射并立刻生效 */
@Composable
private fun ManualMatchOverlay(
    manual: DanmuManualState,
    onKeyword: (String) -> Unit,
    onSearch: () -> Unit,
    onPickAnime: (AnimeItem) -> Unit,
    onPickEpisode: (BangumiEpisode) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.94f))
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "←",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                modifier = Modifier.clickable(onClick = onBack).padding(8.dp),
            )
            Text(
                manual.selected?.animeTitle ?: "手动匹配弹幕",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text(
                "✕",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.clickable(onClick = onClose).padding(8.dp),
            )
        }

        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = manual.keyword,
                onValueChange = onKeyword,
                singleLine = true,
                placeholder = { Text("番剧名") },
                modifier = Modifier.weight(1f),
            )
            Text(
                "搜索",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(onClick = onSearch).padding(12.dp),
            )
        }

        manual.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
        }
        if (manual.searching || manual.loadingEpisodes) {
            LoadingSpinner(Modifier.padding(16.dp), size = 20.dp)
        }

        LazyColumn(Modifier.fillMaxSize()) {
            if (manual.selected == null) {
                itemsIndexed(manual.animes) { _, anime ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPickAnime(anime) }
                            .padding(vertical = 10.dp),
                    ) {
                        Text(
                            anime.animeTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOfNotNull(
                                anime.episodeCount.takeIf { it > 0 }?.let { "共 $it 集" },
                                anime.startDate.take(4).takeIf { it.length == 4 },
                                anime.type.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                }
            } else {
                itemsIndexed(manual.episodes) { _, ep ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPickEpisode(ep) }
                            .padding(vertical = 10.dp),
                    ) {
                        Text(
                            "${ep.episodeNumber}.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(28.dp),
                        )
                        Text(
                            ep.episodeTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}


/**
 * 锁图标（2026-11-02 用户指定语义）：图标表示**当前状态**，不是"点下去会变成什么"。
 * - `locked = false`（没锁）→ 画一把**开着的锁**（锁梁右腿插在锁体上、左侧翘起）
 * - `locked = true`（锁着）→ 画一把**合上的锁**（锁梁两条腿都插进锁体）
 *
 * 和底栏、HUD 那批图标同一套语言：纯白、1.8dp 圆头描边 + 实心锁体。
 */
@Composable
private fun LockIcon(locked: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        val bodyTop = h * 0.46f
        // 锁体
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(w * 0.18f, bodyTop),
            size = Size(w * 0.64f, h * 0.40f),
            cornerRadius = CornerRadius(2.dp.toPx()),
        )
        // 锁梁
        val r = w * 0.21f
        val cx = w / 2f
        val cy = bodyTop - h * 0.16f
        val rect = Rect(cx - r, cy - r, cx + r, cy + r)
        val path = Path()
        if (locked) {
            path.moveTo(cx - r, bodyTop)
            path.lineTo(cx - r, cy)
            path.arcTo(rect, 180f, 180f, false)
            path.lineTo(cx + r, bodyTop)
        } else {
            path.moveTo(cx + r, bodyTop)
            path.lineTo(cx + r, cy)
            path.arcTo(rect, 0f, -180f, false)
        }
        drawPath(path, Color.White, style = stroke)
    }
}

/**
 * 播放/暂停图标（2026-11-02 用户反馈："播放按钮比暂停略大，切换后进度条上下跳，播放按钮偏上"）。
 *
 * 根因是原来用 "▶" / "❚❚" 两个字符画图标：它们命中不同的回退字体，**行高不一样**，
 * 切换时按钮高度变 1~2dp → 底部这一块整体变高/变矮 → 顶在上面的进度条跟着上下跳；
 * 三角形字形的视觉重心又天然偏上（字形盒的下沿留给基线以下空间）。
 *
 * 改成 Canvas 画固定尺寸的图形：两个状态的盒子大小完全一样，几何中心即视觉中心。
 */
@Composable
private fun PlayPauseButton(paused: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = ICON_BUTTON_WIDTH, height = ICON_BUTTON_HEIGHT)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(ICON_GLYPH_SIZE)) {
            val w = size.width
            val h = size.height
            if (paused) {
                // 右向三角形：右侧留一点白，整体稍微左移，视觉重心才落在正中
                val path = Path().apply {
                    moveTo(w * 0.10f, 0f)
                    lineTo(w * 0.94f, h / 2f)
                    lineTo(w * 0.10f, h)
                    close()
                }
                drawPath(path, Color.White)
            } else {
                // 两根竖条，整体居中（宽度比三角形小，避免暂停态看着比播放态"胖"）
                val barWidth = w * 0.30f
                val gap = w * 0.18f
                val startX = (w - (barWidth * 2 + gap)) / 2f
                val radius = CornerRadius(2.dp.toPx())
                drawRoundRect(Color.White, Offset(startX, 0f), Size(barWidth, h), radius)
                drawRoundRect(Color.White, Offset(startX + barWidth + gap, 0f), Size(barWidth, h), radius)
            }
        }
    }
}

/**
 * 「下一集」图标（2026-11-02 按用户要求也改成 Canvas）：三角形 + 右侧竖条，
 * 和播放/暂停同一套尺寸，免得"文字图标 + 手绘图标"混排出粗细不一的观感。
 * 没有下一集时整块按钮变暗且不可点。
 */
@Composable
private fun NextButton(enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) Color.White else Color.White.copy(alpha = 0.3f)
    Box(
        Modifier
            .size(width = ICON_BUTTON_WIDTH, height = ICON_BUTTON_HEIGHT)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(ICON_GLYPH_SIZE)) {
            val w = size.width
            val h = size.height
            val barWidth = w * 0.13f
            val gap = w * 0.10f
            val barX = w - barWidth
            // 三角形停在竖条左侧留出 gap，右向三角整体左移一点补偿视觉重心
            val path = Path().apply {
                moveTo(w * 0.08f, 0f)
                lineTo(barX - gap, h / 2f)
                lineTo(w * 0.08f, h)
                close()
            }
            drawPath(path, color)
            drawRoundRect(
                color,
                Offset(barX, 0f),
                Size(barWidth, h),
                CornerRadius(barWidth / 2f),
            )
        }
    }
}

/** 底部文字按钮：选集 / 倍速 / 音轨 / 字幕 */
@Composable
private fun BottomLabel(text: String, pad: Dp = LABEL_PAD_BASE, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = pad, vertical = 8.dp),
    )
}

/**
 * 右下角按钮组的内边距（2026-11-05）。
 *
 * 原来固定 10dp（相邻间距 20dp），本机正合适，但更大的手机显得一排按钮之间空得太宽。
 * 现在按底部那一行的实际宽度收缩：≤ [LABEL_PAD_BASELINE_DP]（830dp，本机 873dp 就在这附近）
 * 基本保持 10 → 9dp；再宽按 (基线/宽度)² 收（超线性），最低 [LABEL_PAD_MIN]，再低就点不准了。
 * 想整体更紧/更松只改这三个常量。
 */
private val LABEL_PAD_BASE = 10.dp
private val LABEL_PAD_MIN = 5.dp
private const val LABEL_PAD_MIN_FACTOR = 0.5f
private const val LABEL_PAD_BASELINE_DP = 830f

/**
 * 控件层自动隐藏延时。
 * 2026-11-03 用户定的最终值：3s（够点一次、又不至于一直挡画面）。
 */
private const val CONTROLS_HIDE_MS = 3_000L

/**
 * 锁定后「解锁」胶囊的自动隐藏延时。比控件层更短——锁定态屏幕上只剩这颗钮，
 * 早点收掉更干净。2026-11-03 用户定的最终值：2s。
 */
private const val LOCK_PILL_HIDE_MS = 2_000L

/** 续播提示卡的存活时间（用户定的 3s）：到点自动收，不挡画面 */
private const val RESUME_HINT_MS = 3_000L

/** 播放信息浮窗的刷新间隔（2026-11-14 用户定的 5s）：丢帧/缓存时长/解码方式都会变 */
private const val INFO_REFRESH_MS = 5_000L

/**
 * 切换解码档位后等多久再重读浮窗（2026-12-02）。`video-reload` 是异步的，
 * 立刻读 `hwdec-current` 还是旧值；700ms 够解码器重建完，又不至于让用户干等。
 */
private const val HWDEC_SETTLE_MS = 700L

/** 选集浮窗宽度（横屏下约占 1/3） */
private val PANEL_WIDTH = 300.dp

/** 播放/暂停按钮的点击区（固定尺寸：两个状态必须完全一致，否则切换时底栏高度会变） */
private val ICON_BUTTON_WIDTH = 52.dp
private val ICON_BUTTON_HEIGHT = 40.dp

/** Canvas 里图形本身占的画布尺寸 */
private val ICON_GLYPH_SIZE = 20.dp

/** 时间文字与进度条之间的间距（底部整块是自下而上排的，加大这个值等于把进度条往下推） */
private val SEEK_BAR_TOP_GAP = 26.dp

/** 锁定按钮：圆形点击区与图标画布 */
private val LOCK_BUTTON_SIZE = 44.dp
private val LOCK_ICON_SIZE = 22.dp

/** 锁图标的视觉居中补偿（负值 = 上移）：实心锁体偏重，几何居中看起来会低一点 */
private val LOCK_ICON_LIFT = (-1.5).dp

/** 字幕调整步长：字号 10%、位置 2、偏移 0.5s */
private const val SUB_SCALE_STEP = 0.1f
private const val SUB_POS_STEP = 2f
private const val SUB_DELAY_STEP = 0.5f

/** 弹幕时间轴校准步长（DEVELOPMENT.md §6.4：±0.5s） */
private const val SHIFT_STEP = 0.5f

/**
 * 弹幕字号步长。演进：8（48→56，跨度太大）→ 4（约 8% 变化）→ **1（用户要最精细，2026-11-02）**。
 * 步长 1 时每按一次变化约 2%，看着几乎不动，但能靠连点逐步微调到"刚好"的那一档。
 */
private const val FONT_STEP = 1

/** 字号可调范围（DEVELOPMENT.md §6.6） */
private val FONT_RANGE = 24..160

/** 弹幕透明度：范围 20%–100%、步长 5%（全透明等于看不见弹幕，留 20% 当"最淡"） */
private const val OPACITY_MIN_PCT = 20
private const val OPACITY_STEP_PCT = 5

/** 时间格式化：手势 HUD 与底部进度共用 */
internal fun fmt(sec: Double): String {
    if (sec.isNaN() || sec <= 0) return "00:00"
    val total = sec.toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun trimSpeed(s: Float): String =
    if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()
