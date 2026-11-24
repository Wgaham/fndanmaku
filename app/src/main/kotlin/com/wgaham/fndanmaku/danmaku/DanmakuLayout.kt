package com.wgaham.fndanmaku.danmaku

/**
 * 轨道分配（虚拟画布 1920×1080 的"行"坐标，DEVELOPMENT.md §6.2 第 2 条）。
 *
 * 滚动弹幕的入轨判定用"上一条的尾巴是否已经让出右边缘"这个经典条件：
 * 上一条进入时刻 t0、速度 v0、宽度 w0，在时刻 t 的左边缘 x0 = W - v0*(t-t0)，
 * 要求 x0 + w0 ≤ W - gap 才能入轨；所有轨道都不满足就丢弃（B 站行为：密集时变少不重叠）。
 *
 * **2026-11-11 改：滚动与顶部/底部固定弹幕共用同一张行表。**
 * 之前固定弹幕走独立的小池子、滚动走本类的轨道数组，两套分配器互不知情，
 * 于是滚动轨（第 0 轨就在屏幕最上沿）必然盖住顶部固定弹幕。现在的口径：
 * - 固定弹幕**先占行**（[claimFixedRow]，顶部从第 0 行往下、底部从最后一行往上）；
 * - 滚动轨分配（[findTrack]）跳过"该条弹幕经过时正被固定弹幕占着"的行；
 * - 行坐标统一用 [trackY]：固定弹幕也从屏幕边缘按同一套行高排，不再用独立的 24px margin，
 *   这样"第 N 行"对两种类型是同一个 y（否则光靠行号对不上，还是要重叠）。
 *
 * 纯离线计算，一次遍历，渲染阶段零逻辑。
 */
class DanmakuLayout(
    width: Int = DanmakuStyle.PLAY_RES_X,
    height: Int = DanmakuStyle.PLAY_RES_Y,
    fontSize: Int = DanmakuStyle.DEFAULT_FONT_SIZE,
    areaRatio: Float = 1f,
    density: Int = 30,
) {
    private val screenWidth = width.toFloat()
    private val lineHeight = (fontSize * DanmakuStyle.LINE_HEIGHT_FACTOR).toInt().coerceAtLeast(1)

    /** 全屏行数：固定弹幕贴屏幕上下边缘，按这个算（不受 areaRatio 限制） */
    private val totalRows: Int = (height / lineHeight).coerceAtLeast(1)

    /** 滚动轨道数：受显示区域占比、同屏密度、全屏行数三者共同约束 */
    val trackCount: Int = run {
        val byArea = (height * areaRatio / lineHeight).toInt()
        byArea.coerceIn(1, minOf(density.coerceAtLeast(1), totalRows))
    }

    private val lastEnterTime = FloatArray(trackCount) { MIN_TIME }
    private val lastWidth = FloatArray(trackCount) { 0f }
    private val lastSpeed = FloatArray(trackCount) { 0f }

    /** 每行上固定弹幕的占用：freeAt 给固定弹幕自己排队，spans 给滚动轨避让 */
    private val fixedFreeAt = FloatArray(totalRows) { MIN_TIME }
    private val fixedSpans = Array(totalRows) { ArrayList<FloatArray>(0) }

    /** 行 y 坐标（行中心）。滚动与固定弹幕共用 */
    fun trackY(track: Int): Int = (lineHeight * track + lineHeight / 2)

    /**
     * 给顶部/底部固定弹幕分配一行（2026-11-11）。
     *
     * 顶部从第 0 行往下最多 [DanmakuStyle.FIXED_TOP_LINES] 行，底部从最后一行往上最多
     * [DanmakuStyle.FIXED_BOTTOM_LINES] 行（2026-11-17 用户定：顶部 2 行、底部 1 行）；
     * 两侧共用 [fixedFreeAt]，所以行数不够（显示区域很小）时上/下也不会抢同一行，抢不到就丢弃。
     *
     * @param durationSec 本条停留时长（按字数 3s / 4s，见 `DanmakuPlanner.fixedDuration`），
     *   同时决定这一行多久后能被下一条固定弹幕复用、以及滚动弹幕避让多久
     * @return 分配到的行号；null 表示该方向没有空行，应丢弃这条
     */
    fun claimFixedRow(isTop: Boolean, timeSec: Float, durationSec: Float): Int? {
        val maxLines = if (isTop) DanmakuStyle.FIXED_TOP_LINES else DanmakuStyle.FIXED_BOTTOM_LINES
        val lines = minOf(maxLines, totalRows)
        for (i in 0 until lines) {
            val row = if (isTop) i else totalRows - 1 - i
            // 顶部行：上一条显示完还要再空 TOP_COOLDOWN_SECONDS 才接受下一条。
            // 这段空档是**故意留的**——顶部弹幕一结束，滚动弹幕就能用这一行，
            // 顶部因此变成"顶部 → 滚动 → 顶部"交替占用，而不是一直霸着最上面两行（2026-11-17）。
            // 底部只有 1 行，不做冷却（否则底部会稀到几乎不出现）。
            val readyAt = if (isTop) {
                fixedFreeAt[row] + DanmakuStyle.TOP_COOLDOWN_SECONDS
            } else {
                fixedFreeAt[row]
            }
            if (timeSec < readyAt) continue
            val end = timeSec + durationSec
            fixedFreeAt[row] = end
            fixedSpans[row].add(floatArrayOf(timeSec, end))
            return row
        }
        return null
    }

    /**
     * @return 分配到的轨道下标；null 表示全满（或被固定弹幕占着），应该丢弃这条
     *
     * 避让窗口从"整条滚动时长"缩短到 [DanmakuStyle.SCROLL_GUARD_SECONDS]（2026-11-17 晚）：
     * 滚动弹幕入场 10 秒后已经走到屏幕最左侧，和居中的顶部弹幕不再重叠，
     * 这时就该把这一行**让回给顶部弹幕**，而不是傻等到 12 秒走完——
     * 原来那样顶部行几乎永远被滚动弹幕"预定"，顶部只能长期挂着或干脆不来。
     */
    fun findTrack(timeSec: Float, textWidth: Float, speed: Float, gap: Float = 8f): Int? {
        for (i in 0 until trackCount) {
            // 固定弹幕占着这一行的时段里，滚动弹幕不能进来冲上去
            if (blockedByFixed(i, timeSec, timeSec + DanmakuStyle.SCROLL_GUARD_SECONDS)) continue
            if (lastEnterTime[i] == MIN_TIME) {
                occupy(i, timeSec, textWidth, speed)
                return i
            }
            val elapsed = timeSec - lastEnterTime[i]
            if (elapsed < 0f) continue
            // 上一条此刻的左边缘
            val prevLeft = screenWidth - lastSpeed[i] * elapsed
            if (prevLeft + lastWidth[i] + gap <= screenWidth) {
                occupy(i, timeSec, textWidth, speed)
                return i
            }
        }
        return null
    }

    /**
     * 该行在 [from, to) 期间是否与任一条固定弹幕的停留时段相交。
     *
     * spans 是**按开始时间递增**加入的（`DanmakuPlanner` 第一遍按 `startSec` 升序遍历，
     * `claimFixedRow` 的 timeSec 单调不减），所以一旦碰到 `s[0] >= to`（比这条滚动弹幕还晚开始的）
     * 就可以直接收工。没有这个提前退出时，越往后播、该行历史 span 越多，
     * 每条滚动弹幕都要把整段历史扫一遍（2026-11-17 修）。
     */
    private fun blockedByFixed(row: Int, from: Float, to: Float): Boolean {
        val spans = fixedSpans[row]
        for (s in spans) {
            if (s[0] >= to) break
            if (from < s[1] && to > s[0]) return true
        }
        return false
    }

    private fun occupy(track: Int, timeSec: Float, width: Float, speed: Float) {
        lastEnterTime[track] = timeSec
        lastWidth[track] = width
        lastSpeed[track] = speed
    }

    private companion object {
        const val MIN_TIME = -1e9f
    }
}
