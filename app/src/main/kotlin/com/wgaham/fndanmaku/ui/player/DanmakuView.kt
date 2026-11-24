package com.wgaham.fndanmaku.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Choreographer
import android.view.View
import com.wgaham.fndanmaku.danmaku.DanmakuEntry
import com.wgaham.fndanmaku.danmaku.DanmakuStyle
import java.io.File
import kotlin.math.abs

/**
 * 弹幕自绘层（DEVELOPMENT.md §6.3）。
 *
 * 三条铁律都落在这里：
 * 1. **唯一时钟 = 播放器 position**：外部每 200ms 喂一次 `submit()`，帧间用 uptime 做线性插值。
 *    暂停时不再推进，seek 时（预测与实际差 > 0.35s）直接跳到实际位置。
 * 2. **每帧零计算**：位置/轨道/宽度在 [com.wgaham.fndanmaku.danmaku.DanmakuPlanner] 里离线算完，
 *    这里只做 `t → x` 的线性插值。
 * 3. **不做对象分配**：onDraw 里没有 new，画布用 scale 适配虚拟坐标 1920×1080。
 */
class DanmakuView(context: Context) : View(context) {

    /** 规划结果（由 ViewModel 重算后推过来） */
    var entries: List<DanmakuEntry> = emptyList()
        set(value) {
            // 同一个实例直接跳过（2026-11-17）：播放中 position 每 200ms 变一次，`PlayerScreen`
            // 会整个重组，`AndroidView.update` 每次都把 state.danmuPlan 重新赋值一遍。
            // 不判重的话 resetCursor() 会跟着每 200ms 从第 0 条重新扫到当前时间——
            // 播到 20 分钟、几千条弹幕时，这是纯白扫的 O(n)。
            if (field === value) return
            field = value
            resetCursor()
            invalidate()
        }

    var fontSize: Int = DanmakuStyle.DEFAULT_FONT_SIZE
        set(value) {
            if (field == value) return
            field = value
            fillPaint.textSize = value.toFloat()
            strokePaint.textSize = value.toFloat()
            strokePaint.strokeWidth = (value / 18f).coerceAtLeast(1.5f)
            // 字号变了基线偏移必须跟着重算，否则字会整体偏上/偏下
            baselineOffset = -(fillPaint.fontMetrics.ascent + fillPaint.fontMetrics.descent) / 2f
            invalidate()
        }

    var opacity: Float = 1f
        set(value) {
            if (field == value) return
            field = value
            alphaValue = (value.coerceIn(0f, 1f) * 255).toInt()
            invalidate()
        }

    var danmakuVisible: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (value) ensureFrames() else invalidate()
        }

    // isSubpixelText（2026-11-17）：默认 false 时 Skia 把每个字形的落点单独 round 到整像素，
    // 滚动弹幕每帧 x 的小数部分在变 → 相邻字之间的距离一会儿 47px 一会儿 49px，整句看着像弹簧伸缩。
    // 打开后落点保留小数、位置走字形图集的 1/4 像素量化，draw 次数/字形数都不变，代价只是图集条目最多 ×4。
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isSubpixelText = true
        textSize = fontSize.toFloat()
        typeface = loadBundledTypeface(context)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        // 描边必须和填字同一套落点，否则描边取整、填字不取整，边上会露出半像素毛边
        isSubpixelText = true
        textSize = fontSize.toFloat()
        strokeWidth = (fontSize / 18f).coerceAtLeast(1.5f)
        color = Color.BLACK
        typeface = fillPaint.typeface
    }

    private var alphaValue = 255
    private var baselineOffset = 0f

    // ---- 时钟 ----
    //
    // 2026-11-03 改：不再"以 position 为准、偏差大就跳"。
    // 原因：mpv 的 time-pos 200ms 才更新一次、偶尔停滞或回退，一旦与我们自己的预测差 > 0.35s
    // 就硬跳，屏幕上就是文字先往右闪再往左闪（用户反馈的"左右抖动"）。
    //
    // 现在的模型：**渲染只认本地帧时钟 clockSec**（Choreographer 的 frameTimeNanos 累加），
    // position 只当"参考位置" targetSec，靠每帧微调速度（±6%）慢慢把差值吃掉。
    // 只要差值在 SOFT_DRIFT 以内就不跳；超过 HARD_DRIFT 才认定是 seek / 换集，直接对齐。
    // 代价：允许弹幕相对画面有最多 ~0.4s 的缓慢漂移（用户明确接受），换来滚动完全平顺。
    private var clockSec = 0f
    private var targetSec = 0f
    private var lastFrameNanos = 0L
    private var playing = false
    private var speed = 1f

    // ---- 绘制游标（避免每帧扫全表） ----
    private var cursor = 0

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        if (!danmakuVisible) {
            lastFrameNanos = 0L
            return@FrameCallback
        }
        if (playing) {
            // 用帧时间戳算 dt：比在回调里读 uptime 更准，掉帧时也能一次补足
            val dt = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat()
            }
            lastFrameNanos = frameTimeNanos
            if (dt > 0f) {
                // 漂移修正：速度最多偏 ±DRIFT_MAX_ADJUST，把 target - clock 慢慢吃掉
                val drift = targetSec - clockSec
                val adjust = (drift * DRIFT_GAIN).coerceIn(-DRIFT_MAX_ADJUST, DRIFT_MAX_ADJUST)
                clockSec += dt * speed * (1f + adjust)
            }
            advanceCursor()
            // 全部播完就别再每帧重绘了（长静默片段省一次无用的 draw + 一次 vsync 唤醒）
            if (cursor < entries.size) invalidate()
        } else {
            lastFrameNanos = 0L
        }
        postFrame()
    }

    init {
        setWillNotDraw(false)
        baselineOffset = -(fillPaint.fontMetrics.ascent + fillPaint.fontMetrics.descent) / 2f
    }

    /**
     * 外部喂时钟。播放中传入的 pos 与预测值接近就沿用插值（避免 200ms 一跳），
     * 差得多说明 seek 了，直接对齐。
     */
    fun submit(pos: Float, paused: Boolean, speedValue: Float) {
        targetSec = pos
        speed = speedValue
        val wasPlaying = playing
        playing = !paused

        // 只有这几种情况才硬对齐：暂停、刚起播、以及差值大到不可能是漂移（seek / 换集）
        val snap = paused || !wasPlaying || abs(pos - clockSec) > HARD_DRIFT
        if (snap) {
            clockSec = pos
            lastFrameNanos = 0L
            resetCursor()
        }
        if (playing) ensureFrames() else invalidate()
    }

    private fun postFrame() {
        if (isAttachedToWindow) Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun ensureFrames() {
        if (!isAttachedToWindow || !playing || !danmakuVisible) return
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun resetCursor() {
        cursor = 0
        advanceCursor()
    }

    /** 游标推进到"还没结束的第一条" */
    private fun advanceCursor() {
        while (cursor < entries.size) {
            val e = entries[cursor]
            if (e.startSec + e.durationSec >= clockSec) break
            cursor++
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureFrames()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!danmakuVisible || entries.isEmpty() || width == 0 || height == 0) return
        advanceCursor()

        // 等比缩放：以前 x/y 各按各自比例缩放，宽屏上字被横向拉扁（2026-11-01 用户反馈）
        val scale = height / DanmakuStyle.PLAY_RES_Y.toFloat()
        canvas.save()
        canvas.scale(scale, scale)

        // 等比缩放后可视的虚拟宽度（宽屏比 1920 更宽）；弹幕从这条边进来
        val screenW = width / scale
        val t = clockSec
        var i = cursor
        while (i < entries.size) {
            val e = entries[i]
            if (e.startSec > t) break
            val x: Float
            var fade = 1f
            if (e.mode == 1) {
                val progress = ((t - e.startSec) / e.durationSec).coerceIn(0f, 1f)
                x = screenW - (screenW + e.width) * progress
                // 已经完全飘出左边的直接跳过，不再白白描边+填字（大密度场景能省不少 draw 调用）
                if (x + e.width < 0f) {
                    i++
                    continue
                }
            } else {
                x = (screenW - e.width) / 2f
                // 固定弹幕最后 0.2s 线性淡出（2026-11-11）：到点直接消失太跳
                val end = e.startSec + e.durationSec
                if (t > end - FADE_OUT_SECONDS) {
                    fade = ((end - t) / FADE_OUT_SECONDS).coerceIn(0f, 1f)
                }
            }
            drawOne(canvas, e, x, fade)
            i++
        }
        canvas.restore()
    }

    private fun drawOne(canvas: Canvas, e: DanmakuEntry, x: Float, fade: Float = 1f) {
        val y = e.y + baselineOffset
        fillPaint.color = e.rgb
        val a = (alphaValue * fade).toInt().coerceIn(0, 255)
        fillPaint.alpha = a
        strokePaint.alpha = a
        // 先描边再填字，保证任何背景都看得清
        canvas.drawText(e.text, x, y, strokePaint)
        canvas.drawText(e.text, x, y, fillPaint)
    }

    private companion object {
        /** 固定弹幕最后这段时长内线性淡出（2026-11-11）；滚动弹幕不淡出，出左边就没了 */
        const val FADE_OUT_SECONDS = 0.2f

        /**
         * 差值超过这个值才认定是 seek / 换集，直接对齐（正常 200ms 轮询的抖动远小于它）。
         * 0.8s 这个量级：小于它靠软修正慢慢吃，肉眼看不出时间轴偏了；大于它必然是人跳了进度。
         */
        const val HARD_DRIFT = 0.8f

        /** 每帧的速度修正系数：drift=0.4s 时修正 0.4*0.6=24% → 被下限截到 6% */
        const val DRIFT_GAIN = 0.6f

        /** 速度修正上限：±6%，再大就能看出弹幕忽快忽慢了 */
        const val DRIFT_MAX_ADJUST = 0.06f

        fun loadBundledTypeface(context: Context): Typeface {
            // 路径常量与 PlayerViewModel 的测量 Paint 共用，见 DanmakuStyle.FONT_FILE_RELATIVE
            val f = File(context.filesDir, DanmakuStyle.FONT_FILE_RELATIVE)
            if (!f.exists()) return Typeface.DEFAULT
            return runCatching { Typeface.createFromFile(f) }.getOrDefault(Typeface.DEFAULT)
        }
    }
}
