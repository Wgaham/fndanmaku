package com.wgaham.fndanmaku.danmaku

import com.wgaham.fndanmaku.data.danmu.DanmakuItem
import kotlin.math.roundToInt

/**
 * 一条"排好位置"的弹幕。坐标全部是虚拟画布 1920×1080，
 * 由渲染层按 View 实际尺寸缩放（ASS 时代的坐标习惯，重算逻辑可以原样复用）。
 */
data class DanmakuEntry(
    val text: String,
    /** 十进制 RGB */
    val rgb: Int,
    /** 1 滚动 / 4 底部 / 5 顶部 */
    val mode: Int,
    val startSec: Float,
    val durationSec: Float,
    /** 文本垂直中心（虚拟坐标） */
    val y: Float,
    /** 文本宽度（虚拟坐标），由 measure 给出 */
    val width: Float,
)

/**
 * 弹幕离线规划（DEVELOPMENT.md §6.2）。
 *
 * 一次遍历把所有弹幕的"什么时候出现、哪条轨道、多宽"全部算好，
 * 渲染阶段只做 t → x 的线性插值，**零碰撞计算**。
 * 纯函数：同样的输入永远同样的输出，所以样式/校准改变时重算一次即可。
 */
object DanmakuPlanner {

    data class Result(
        val entries: List<DanmakuEntry>,
        /** 参与渲染的条数 */
        val emitted: Int,
        /** 因轨道满/模式被关掉/时间越界而丢掉的条数 */
        val dropped: Int,
    )

    fun plan(
        items: List<DanmakuItem>,
        fontSize: Int = DanmakuStyle.DEFAULT_FONT_SIZE,
        areaRatio: Float = 1f,
        density: Int = 30,
        shiftSec: Double = 0.0,
        showTop: Boolean = true,
        showBottom: Boolean = true,
        /**
         * 文字宽度测量。UI 层传真实 Paint 度量；没有 Paint 时退回估算，
         * 偏差只影响"入轨时机与滚动速度"，肉眼无感。
         */
        measure: (String, Int) -> Float = ::estimateWidth,
    ): Result {
        val screenWidth = DanmakuStyle.PLAY_RES_X.toFloat()
        val layout = DanmakuLayout(
            width = DanmakuStyle.PLAY_RES_X,
            height = DanmakuStyle.PLAY_RES_Y,
            fontSize = fontSize,
            areaRatio = areaRatio,
            density = density,
        )

        val entries = ArrayList<DanmakuEntry>(items.size)
        var dropped = 0

        // 按时间排序。⚠️ 符号方向：出现时间 = 原时间 - shift，所以 **shift 越大弹幕越早出现**
        // （2026-12-02 更正：原注释写的"shift>0 表示整体延后"与公式相反）。
        // UI 上已经不再暴露正负号，弹幕面板是「提前 / 延后」两个按钮，见 PlayerScreen 的 AdjustRow 调用点。
        val sorted = items
            .asSequence()
            .filter { (it.mode != 5 || showTop) && (it.mode != 4 || showBottom) }
            .map { it to (it.timeSec - shiftSec.toFloat()) }
            .sortedBy { it.second }
            .toList()

        // 第一遍：顶部 / 底部固定弹幕**先占行**（2026-11-11）。顺序很重要——反过来先排滚动，
        // 最顶几行会被滚动占满，固定弹幕只能叠在滚动弹幕上（原来的 bug）。
        for ((item, showAt) in sorted) {
            if (item.mode != 4 && item.mode != 5) continue
            val text = item.text.trim()
            if (text.isEmpty() || showAt < 0f) {
                dropped++
                continue
            }
            // 顶部弹幕不做时间窗过滤了（2026-11-17 晚改）：改由「显示完冷却 5s + 滚动避让 10s」
            // 在 DanmakuLayout 里动态错开，谁先占谁用，见 DanmakuStyle.TOP_COOLDOWN_SECONDS
            val duration = fixedDuration(text)
            val row = layout.claimFixedRow(item.mode == 5, showAt, duration)
            if (row == null) {
                dropped++
                continue
            }
            entries += DanmakuEntry(
                text = text,
                rgb = item.color,
                mode = item.mode,
                startSec = showAt,
                durationSec = duration,
                y = layout.trackY(row).toFloat(),
                width = measure(text, fontSize),
            )
        }

        // 第二遍：滚动弹幕。findTrack 会跳过"这条经过时正被固定弹幕占着"的行。
        for ((item, showAt) in sorted) {
            if (item.mode != 1) {
                if (item.mode != 4 && item.mode != 5) dropped++ // 6/7 等高级弹幕不做
                continue
            }
            val text = item.text.trim()
            if (text.isEmpty() || showAt < 0f) {
                dropped++
                continue
            }
            val textWidth = measure(text, fontSize)
            val speed = (screenWidth + textWidth) / DanmakuStyle.ROLL_SECONDS
            val track = layout.findTrack(showAt, textWidth, speed)
            if (track == null) {
                dropped++
                continue
            }
            entries += DanmakuEntry(
                text = text,
                rgb = item.color,
                mode = 1,
                startSec = showAt,
                durationSec = DanmakuStyle.ROLL_SECONDS,
                y = layout.trackY(track).toFloat(),
                width = textWidth,
            )
        }

        // 渲染层的 cursor 是"按 startSec 顺序往后扫"（见 DanmakuView.advanceCursor），
        // 两遍规划后顺序是"固定在前、滚动在后"，必须重新按时间排一次
        entries.sortBy { it.startSec }

        return Result(entries, entries.size, dropped)
    }

    /**
     * 固定弹幕停留时长（2026-11-11 用户规则）：≤7 个字符 3s，否则 4s。
     * 按**码点**算，一个中文算 1（`text.length` 会把 emoji 算成 2，这里不用）。
     */
    private fun fixedDuration(text: String): Float {
        val chars = text.codePointCount(0, text.length)
        return if (chars <= DanmakuStyle.FIXED_SHORT_MAX_CHARS) {
            DanmakuStyle.FIXED_SHORT_SECONDS
        } else {
            DanmakuStyle.FIXED_LONG_SECONDS
        }
    }

    /** 没有字体度量时的兜底：ASCII 约 0.55em、CJK 约 1em */
    fun estimateWidth(text: String, fontSize: Int): Float {
        var w = 0f
        for (ch in text) {
            w += if (ch.code < 128) fontSize * 0.55f else fontSize.toFloat()
        }
        return w.coerceAtLeast(fontSize * 0.5f).roundToInt().toFloat()
    }
}
