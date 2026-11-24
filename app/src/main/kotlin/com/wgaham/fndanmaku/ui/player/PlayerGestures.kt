package com.wgaham.fndanmaku.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 播放页手势层（C7）。位置在**视频之上、控件层之下**：
 * 控件上的按钮 / 进度条先命中，不会误触；空白处的手势才落在这里。
 *
 * - 单击：开关控件层（锁定态也要能用，否则「解锁」胶囊收起后再也叫不出来）
 * - 双击：播放 / 暂停（锁定态无效）
 * - 横向拖：拖进度，松手才真正 seek（拖动中底部进度条同步显示目标位置）
 * - 纵向拖：左半屏调亮度、右半屏调音量
 * - 长按：临时 2x 倍速，松手恢复原来的倍速
 *
 * 顶部一窄带（`TOP_GUARD_FRACTION`）里**向下**拖不接管纵向手势：那里是系统拉状态栏的起手区，
 * 接管了就会变成"想拉状态栏结果调了亮度"（2026-11-05 用户反馈）。横向拖进度、向上调亮度/音量
 * 在这一带仍然可用。见 `AXIS_TOP_GUARD` 的注释。
 *
 * 亮度走 `Window.attributes.screenBrightness`（只影响本页面，退出还原成系统值），
 * 音量走 `AudioManager.STREAM_MUSIC`（flag=0，不要系统那条音量条）。
 */
@Composable
fun PlayerGestureLayer(
    gesturesEnabled: Boolean,
    position: Float,
    duration: Float,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onSeekPreview: (Float?) -> Unit,
    onSeekCommit: (Float) -> Unit,
    onBoost: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = remember(context) { context.findActivity() }
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }

    // 进播放页前的亮度：-1 表示"跟随系统"，退出时原样写回去
    val originalBrightness = remember { activity?.window?.attributes?.screenBrightness ?: UNSET }

    var hud by remember { mutableStateOf<Hud?>(null) }
    /** 手势拖动中。长按倍速要避让横向拖进度（长按 400ms 后才触发，拖动一般早于此） */
    var dragging by remember { mutableStateOf(false) }
    /** 这一轮按压是否真的触发过倍速，用来吃掉"长按松手"那一下的单击 */
    var boostFired by remember { mutableStateOf(false) }

    val posState = rememberUpdatedState(position)
    val durState = rememberUpdatedState(duration)

    fun currentBrightness(): Float {
        val override = activity?.window?.attributes?.screenBrightness ?: UNSET
        if (override >= 0f) return override
        // 窗口没设过亮度就读系统值当起点，否则一上手就跳到 50% 会吓人一跳
        return runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f)
    }

    fun applyBrightness(value: Float) {
        val window = activity?.window ?: return
        val lp = window.attributes
        lp.screenBrightness = value.coerceIn(0.02f, 1f)
        window.attributes = lp
    }

    fun currentVolume(): Float {
        val am = audio ?: return 0f
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: return 0f
        return am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }

    fun applyVolume(value: Float) {
        val am = audio ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: return
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (value.coerceIn(0f, 1f) * max).roundToInt(), 0)
    }

    // 离开播放页把亮度还给系统。不还原的话，退出后整个手机还是播放页调暗的那一档
    DisposableEffect(Unit) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            val lp = window.attributes
            lp.screenBrightness = originalBrightness
            window.attributes = lp
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(gesturesEnabled) {
                if (!gesturesEnabled) return@pointerInput
                var startPos = 0f
                var startX = 0f
                var startY = 0f
                var startBrightness = 0f
                var startVolume = 0f
                var dx = 0f
                var dy = 0f
                var axis = AXIS_NONE
                var target = 0f
                // 图标方向用"相对上一帧"的位移趋势，累计到阈值才翻面：逐帧 dx 抖动大，
                // 每帧都改图标会闪（细粒度也没意义，人眼本来就跟不上）
                var trend = 0f
                var icon = HudIcon.Forward

                detectDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        startPos = posState.value
                        startX = offset.x
                        startY = offset.y
                        startBrightness = currentBrightness()
                        startVolume = currentVolume()
                        dx = 0f
                        dy = 0f
                        axis = AXIS_NONE
                        target = startPos
                        trend = 0f
                        icon = HudIcon.Forward
                    },
                    onDrag = { change, amount ->
                        dx += amount.x
                        dy += amount.y
                        if (axis == AXIS_NONE) {
                            // 过了触摸阈值才判方向，避免一点抖动就把单击吃掉
                            if (abs(dx) < viewConfiguration.touchSlop && abs(dy) < viewConfiguration.touchSlop) {
                                change.consume()
                                return@detectDragGestures
                            }
                            axis = when {
                                abs(dx) >= abs(dy) -> AXIS_SEEK
                                // 顶部起手 + 向下 = 用户在拉状态栏（见 AXIS_TOP_GUARD 注释）。
                                // 这一支**不 consume**，把事件原样留给系统，才有机会真的拉下来
                                startY < size.height * TOP_GUARD_FRACTION && dy > 0f -> AXIS_TOP_GUARD
                                startX < size.width / 2f -> AXIS_BRIGHTNESS
                                else -> AXIS_VOLUME
                            }
                        }
                        if (axis == AXIS_TOP_GUARD) return@detectDragGestures
                        change.consume()
                        when (axis) {
                            AXIS_SEEK -> {
                                val total = durState.value
                                // 固定灵敏度：整屏宽 = 5 分钟（2026-11-02 用户反馈）。
                                // 之前按片长比例算，长片一划跳十几分钟、短片一划就到头，手感完全不可控。
                                val delta = dx / size.width * SEEK_FULL_SPAN_SEC
                                // 目标位置仍要夹在 0..总时长里（这里是片长，只是用来限制范围）
                                target = (startPos + delta).coerceIn(0f, total)
                                // 方向看"这一帧往哪边动"：短距离抖动忽略，累计过阈值才翻图标
                                trend += amount.x
                                if (abs(trend) >= ARROW_TREND_PX) {
                                    icon = if (trend > 0f) HudIcon.Forward else HudIcon.Backward
                                    trend = 0f
                                }
                                // 一小时以上的片子时间串多两段（h:mm:ss），宽度按片长选，别一律按最宽的留
                                hud = Hud(
                                    icon,
                                    "${fmt(target.toDouble())} / ${fmt(total.toDouble())}",
                                    if (total >= 3600f) HUD_SEEK_TEXT_WIDTH_LONG else HUD_SEEK_TEXT_WIDTH_SHORT,
                                )
                                onSeekPreview(target)
                            }
                            AXIS_BRIGHTNESS -> {
                                val v = (startBrightness - dy / size.height).coerceIn(0f, 1f)
                                applyBrightness(v)
                                hud = Hud(HudIcon.Brightness, "亮度 ${(v * 100).roundToInt()}%")
                            }
                            AXIS_VOLUME -> {
                                val v = (startVolume - dy / size.height).coerceIn(0f, 1f)
                                applyVolume(v)
                                hud = Hud(HudIcon.Volume, "音量 ${(v * 100).roundToInt()}%")
                            }
                        }
                    },
                    onDragEnd = {
                        dragging = false
                        hud = null
                        if (axis == AXIS_SEEK) onSeekCommit(target)
                        onSeekPreview(null)
                    },
                    onDragCancel = {
                        dragging = false
                        hud = null
                        onSeekPreview(null)
                    },
                )
            }
            .pointerInput(gesturesEnabled) {
                detectTapGestures(
                    onTap = {
                        // 长按倍速松手时也会走到 onTap，那一下不该顺手把控件叫出来
                        if (boostFired) boostFired = false else onTap()
                    },
                    onDoubleTap = { if (gesturesEnabled) onDoubleTap() },
                    onPress = {
                        if (gesturesEnabled) {
                            boostFired = false
                            val job = scope.launch {
                                delay(LONG_PRESS_MS)
                                if (!dragging) {
                                    boostFired = true
                                    hud = Hud(HudIcon.Boost, "2× 倍速")
                                    onBoost(true)
                                }
                            }
                            tryAwaitRelease()
                            job.cancel()
                            if (boostFired) {
                                hud = null
                                onBoost(false)
                            }
                        }
                    },
                )
            },
    ) {
        hud?.let { h ->
            // 提示条贴在上方 1/7 处：正中央会糊住画面主体，1/5 又偏下（2026-11-02 用户两次反馈）
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = maxHeight * HUD_TOP_FRACTION)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudGlyph(h.icon, Modifier.size(HUD_ICON_SIZE))
                    Spacer(Modifier.width(8.dp))
                    // 固定文字区宽度 + 表格数字（tnum），否则拖动手势时数字位数一变
                    // （9% → 10%、59 秒 → 1 分）整个 HUD 就会跟着胀缩（2026-11-02 用户反馈）
                    Text(
                        text = h.text,
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = Color.White,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(h.textWidth),
                    )
                }
            }
        }
    }
}

/** HUD 图标种类：快进 / 快退 / 亮度 / 音量 / 长按倍速 */
private enum class HudIcon { Forward, Backward, Brightness, Volume, Boost }

/**
 * 一条 HUD 提示：图形 + 文字（图形的画法与底栏按钮同一套，见 PlayerScreen 的 Canvas 图标）。
 * `textWidth` 是**固定**的文字区宽度：数字位数变化时整块提示条不能胀缩。
 * 进度那两种由调用方按片长传（`h:mm:ss` 和 `mm:ss` 需要的宽度差不少）。
 */
private data class Hud(
    val icon: HudIcon,
    val text: String,
    val textWidth: Dp = when (icon) {
        HudIcon.Forward, HudIcon.Backward -> HUD_SEEK_TEXT_WIDTH_SHORT
        HudIcon.Brightness, HudIcon.Volume -> HUD_PERCENT_TEXT_WIDTH
        HudIcon.Boost -> HUD_BOOST_TEXT_WIDTH
    },
)

/**
 * HUD 里的小图标（2026-11-02 用户要求与底栏播放/暂停统一视觉）：
 * 全部用 Canvas 画，不再用 `⏩`/`☀`/`🔊` 这类字符——emoji 字形在 MIUI 上会串成彩色、
 * 大小和笔画也不受控，跟手绘图标放一起明显不是一套。
 * 统一 1.6dp 描边、圆头线帽、纯白填充，和播放三角/暂停竖条同一语言。
 */
@Composable
private fun HudGlyph(icon: HudIcon, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)

        when (icon) {
            HudIcon.Forward, HudIcon.Backward -> {
                // 双三角（快进/快退），整体略窄于画布，和底栏单个三角的粗细一致
                val triW = w * 0.38f
                val gap = w * 0.10f
                repeat(2) { i ->
                    val x = i * (triW + gap) + w * 0.04f
                    val path = Path().apply {
                        if (icon == HudIcon.Forward) {
                            moveTo(x, h * 0.12f)
                            lineTo(x + triW, h / 2f)
                            lineTo(x, h * 0.88f)
                        } else {
                            moveTo(x + triW, h * 0.12f)
                            lineTo(x, h / 2f)
                            lineTo(x + triW, h * 0.88f)
                        }
                        close()
                    }
                    drawPath(path, Color.White)
                }
            }

            HudIcon.Brightness -> {
                // 太阳：中心圆 + 8 根射线
                val c = Offset(w / 2f, h / 2f)
                val r = w * 0.20f
                drawCircle(Color.White, r, c, style = stroke)
                repeat(8) { i ->
                    val a = Math.toRadians(i * 45.0)
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    drawLine(
                        color = Color.White,
                        start = Offset(c.x + dx * r * 1.5f, c.y + dy * r * 1.5f),
                        end = Offset(c.x + dx * r * 2.25f, c.y + dy * r * 2.25f),
                        strokeWidth = stroke.width,
                        cap = StrokeCap.Round,
                    )
                }
            }

            HudIcon.Volume -> {
                // 喇叭：梯形箱体 + 两段弧（小喇叭一个弧就够，这里给两道更像"有声音"）
                val body = Path().apply {
                    moveTo(w * 0.08f, h * 0.36f)
                    lineTo(w * 0.26f, h * 0.36f)
                    lineTo(w * 0.46f, h * 0.14f)
                    lineTo(w * 0.46f, h * 0.86f)
                    lineTo(w * 0.26f, h * 0.64f)
                    lineTo(w * 0.08f, h * 0.64f)
                    close()
                }
                drawPath(body, Color.White)
                drawArc(
                    color = Color.White,
                    startAngle = -55f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(w * 0.30f, h * 0.28f),
                    size = Size(w * 0.34f, h * 0.44f),
                    style = stroke,
                )
                drawArc(
                    color = Color.White,
                    startAngle = -50f,
                    sweepAngle = 100f,
                    useCenter = false,
                    topLeft = Offset(w * 0.30f, h * 0.14f),
                    size = Size(w * 0.58f, h * 0.72f),
                    style = stroke,
                )
            }

            HudIcon.Boost -> {
                // 双箭头「»」：和快进的双三角区分开，一眼就能认出是"临时加速"
                repeat(2) { i ->
                    val x = w * 0.08f + i * w * 0.36f
                    drawLine(
                        Color.White,
                        Offset(x, h * 0.20f),
                        Offset(x + w * 0.26f, h / 2f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawLine(
                        Color.White,
                        Offset(x + w * 0.26f, h / 2f),
                        Offset(x, h * 0.80f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** 长按多久算"长按倍速"（detectTapGestures 的自带长按是 500ms，这里自己给定时长） */
private const val LONG_PRESS_MS = 400L

/**
 * 横滑灵敏度：**从屏幕一侧滑到另一侧 = 跳过 5 分钟**（与片长无关，手感恒定）。
 * 演进：1:1 片长（太快）→ 半个片长（仍受片长影响）→ 固定 300s（2026-11-02 用户要求）。
 */
private const val SEEK_FULL_SPAN_SEC = 300f

/** HUD 垂直位置：距顶部 1/7 屏高。放正中央会糊住画面主体，1/5 又偏下（2026-11-02 用户两次要求） */
private const val HUD_TOP_FRACTION = 1f / 7f

/** HUD 里图标画布尺寸（和底栏图形按钮一样是 20dp 见方的观感，略小一号避免压过文字） */
private val HUD_ICON_SIZE = 18.dp

/**
 * HUD 文字区固定宽度（2026-11-02 用户反馈"数字一变 HUD 大小就跟着变"）。
 * 宽度按各类型的最坏情况留：进度是 `H:MM:SS / H:MM:SS`，亮度/音量是 `亮度 100%`，倍速是固定的 `2× 倍速`。
 * 配合 `fontFeatureSettings = "tnum"`（表格数字）后，同一类型里数字怎么变都占同样的宽。
 */
private val HUD_SEEK_TEXT_WIDTH_SHORT = 124.dp   // mm:ss / mm:ss
private val HUD_SEEK_TEXT_WIDTH_LONG = 176.dp    // h:mm:ss / h:mm:ss
private val HUD_PERCENT_TEXT_WIDTH = 92.dp
private val HUD_BOOST_TEXT_WIDTH = 76.dp

/**
 * 方向图标翻面的位移阈值（px）。逐帧 dx 只有零点几到几 px 且带抖动，每帧比一次会闪屏；
 * 累计过这个量再翻，视觉上"跟手"又不抖。（密度无关的 px，横屏约 1~2mm，够用）
 */
private const val ARROW_TREND_PX = 12f

private const val AXIS_NONE = 0
private const val AXIS_SEEK = 1
private const val AXIS_BRIGHTNESS = 2
private const val AXIS_VOLUME = 3
/** 顶部带里向下拖：这一支什么也不做，也不消费事件（= 交还给系统） */
private const val AXIS_TOP_GUARD = 4

/**
 * 顶部"状态栏起手区"占屏幕高度的比例（2026-11-05）。
 *
 * 播放页是全屏沉浸（`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`），从顶部往下拉是系统拉状态栏的手势。
 * 我们的手势层铺满全屏并 `consume()`，起手点一旦落在系统那条窄带下面，就会变成"想拉状态栏、
 * 结果调了亮度/音量"。
 *
 * 取 **1/5**：起手即 1/8（1080p 横屏 ≈ 49dp）仍然容易误触，说明系统那条带比状态栏本身宽，
 * 手也不总是从最边缘起手，所以直接按用户最初的直觉放到 1/5（≈ 78dp）。
 * 这一带里只有**向下**拖让位，向上调亮度/音量、横向拖进度都照常。
 * 要再宽/再窄只改这一个数（`1f / 4f` 更宽，`1f / 6f` 更窄）。
 */
private const val TOP_GUARD_FRACTION = 1f / 5f

/** WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE */
private const val UNSET = -1f

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
