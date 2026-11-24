package com.wgaham.fndanmaku.danmaku

import com.wgaham.fndanmaku.data.danmu.DanmakuItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-11 的回归验证：滚动弹幕不能盖住顶部/底部固定弹幕。
 * 只跑一次（`./gradlew testDebugUnitTest`），规划器是纯 Kotlin，没有 Android 依赖。
 */
class DanmakuPlannerTest {

    private fun item(t: Float, mode: Int, text: String = "测试弹幕内容") =
        DanmakuItem(timeSec = t, text = text, mode = mode, color = 0xFFFFFF)

    private fun overlaps(a: DanmakuEntry, b: DanmakuEntry) =
        a.startSec < b.startSec + b.durationSec && b.startSec < a.startSec + a.durationSec

    private fun denseItems(): List<DanmakuItem> {
        val items = ArrayList<DanmakuItem>()
        for (i in 0 until 300) items += item(i * 0.1f, 1)      // 300 条滚动，0.1s 一条
        for (i in 0 until 20) {
            items += item(i * 1f + 0.3f, 5)                    // 顶部固定
            items += item(i * 1f + 0.6f, 4)                    // 底部固定
        }
        return items
    }

    @Test
    fun scrollNeverCoversFixed() {
        val r = DanmakuPlanner.plan(denseItems())
        val fixed = r.entries.filter { it.mode == 4 || it.mode == 5 }
        val scroll = r.entries.filter { it.mode == 1 }
        assertTrue("应该有固定弹幕输出", fixed.isNotEmpty())
        assertTrue("应该有滚动弹幕输出", scroll.isNotEmpty())
        // 先确认这组样本确实让两类弹幕共用行空间，否则下面的"不重叠"断言是空跑
        val sharedRows = fixed.map { it.y }.toSet().intersect(scroll.map { it.y }.toSet())
        assertTrue("固定弹幕与滚动弹幕没有共用任何行，样本无效", sharedRows.isNotEmpty())
        for (f in fixed) {
            for (s in scroll) {
                if (f.y == s.y) {
                    // 只断言"滚动入场后 SCROLL_GUARD_SECONDS 内不叠字"，不是整条 12 秒
                    // （2026-11-17 改成穿插占用后）：滚动走到最后 2 秒时已经在屏幕最左侧，
                    // 与**居中**的固定弹幕在几何上已经错开，拿整条时长去判会把刻意的放宽误判成 bug。
                    // 对应实现：DanmakuLayout.findTrack 里的 blockedByFixed(t, t + SCROLL_GUARD_SECONDS)。
                    val guardEnd = s.startSec + DanmakuStyle.SCROLL_GUARD_SECONDS
                    assertTrue(
                        "同一行 y=${f.y} 上 mode=${f.mode} 落进了滚动弹幕的避让窗口",
                        !(f.startSec < guardEnd && f.startSec + f.durationSec > s.startSec),
                    )
                }
            }
        }
    }

    @Test
    fun fixedNeverOverlapsFixed() {
        val r = DanmakuPlanner.plan(denseItems())
        val fixed = r.entries.filter { it.mode == 4 || it.mode == 5 }
        for (i in fixed.indices) {
            for (j in i + 1 until fixed.size) {
                val a = fixed[i]
                val b = fixed[j]
                if (a.y == b.y) {
                    assertTrue("固定弹幕在 y=${a.y} 上互相重叠", !overlaps(a, b))
                }
            }
        }
    }

    @Test
    fun entriesSortedByStart() {
        val r = DanmakuPlanner.plan(denseItems())
        for (i in 1 until r.entries.size) {
            assertTrue(
                "entries 未按 startSec 排序（${r.entries[i - 1].startSec} > ${r.entries[i].startSec}）",
                r.entries[i - 1].startSec <= r.entries[i].startSec,
            )
        }
    }

    @Test
    fun fixedDurationByLength() {
        // ≤7 个字符 3s，否则 4s（2026-11-11 用户规则）
        val short = "七个字符测试啊"          // 7 字
        val long = "超过七个字符的固定弹幕"      // 11 字
        val r = DanmakuPlanner.plan(listOf(item(0f, 5, short), item(10f, 5, long)))
        val byText = r.entries.associateBy { it.text }
        assertEquals(3f, byText.getValue(short).durationSec, 0.001f)
        assertEquals(4f, byText.getValue(long).durationSec, 0.001f)
    }

    @Test
    fun topAndBottomStayAtEdges() {
        val r = DanmakuPlanner.plan(denseItems())
        val tops = r.entries.filter { it.mode == 5 }
        val bottoms = r.entries.filter { it.mode == 4 }
        val lineHeight = (DanmakuStyle.DEFAULT_FONT_SIZE * DanmakuStyle.LINE_HEIGHT_FACTOR).toInt()
        assertTrue("顶部固定弹幕应贴顶部", tops.all { it.y < lineHeight * DanmakuStyle.FIXED_TOP_LINES })
        assertTrue(
            "底部固定弹幕应贴底部",
            bottoms.all { it.y > DanmakuStyle.PLAY_RES_Y - lineHeight * (DanmakuStyle.FIXED_BOTTOM_LINES + 1) },
        )
    }

    @Test
    fun topLimitedToTwoRowsBottomToOne() {
        // 2026-11-17 用户规则：顶部同时最多 2 行、底部最多 1 行，超出丢弃
        val items = (0 until 40).flatMap { i ->
            listOf(item(i * 0.1f, 5), item(i * 0.1f + 0.05f, 4))
        }
        val r = DanmakuPlanner.plan(items)
        val topRows = r.entries.filter { it.mode == 5 }.map { it.y }.toSet()
        val bottomRows = r.entries.filter { it.mode == 4 }.map { it.y }.toSet()
        assertTrue("顶部最多只能占 ${DanmakuStyle.FIXED_TOP_LINES} 行，实际 ${topRows.size}", topRows.size <= DanmakuStyle.FIXED_TOP_LINES)
        assertTrue("底部最多只能占 ${DanmakuStyle.FIXED_BOTTOM_LINES} 行，实际 ${bottomRows.size}", bottomRows.size <= DanmakuStyle.FIXED_BOTTOM_LINES)
    }

    @Test
    fun topCooldownDropsBackToBackTops() {
        // 2026-11-17 用户规则：顶部弹幕显示完要空 TOP_COOLDOWN_SECONDS 才接受下一条。
        // 两行 + 各 3s 停留 + 5s 冷却 → 0/1/2 秒连续三条，第三条必须被丢
        val items = listOf(item(0f, 5, "测试"), item(1f, 5, "测试"), item(2f, 5, "测试"))
        val tops = DanmakuPlanner.plan(items).entries.filter { it.mode == 5 }
        assertEquals(2, tops.size)
    }

    @Test
    fun scrollCanTakeTopRowWhenNoTopNearby() {
        // 顶部只在 0s 出现（3s 停留），20s 的滚动弹幕应该能直接用第 0 行
        val items = listOf(item(0f, 5, "测试"), item(20f, 1, "测试"))
        val r = DanmakuPlanner.plan(items)
        val scroll = r.entries.first { it.mode == 1 }
        val row0Y = (DanmakuStyle.DEFAULT_FONT_SIZE * DanmakuStyle.LINE_HEIGHT_FACTOR).toInt() / 2
        assertEquals("滚动弹幕应占用第 0 行", row0Y.toFloat(), scroll.y, 0.001f)
    }

    @Test
    fun laterTopPushesScrollDownOneRow() {
        // 滚动 5s 入场，顶部 12s 出现：顶部先占行，滚动必须让到第 1 行（避让窗口 10s 内相交）
        val items = listOf(item(5f, 1, "测试"), item(12f, 5, "测试"))
        val r = DanmakuPlanner.plan(items)
        val scroll = r.entries.first { it.mode == 1 }
        val lineHeight = (DanmakuStyle.DEFAULT_FONT_SIZE * DanmakuStyle.LINE_HEIGHT_FACTOR).toInt()
        assertEquals("滚动弹幕应被挤到第 1 行", (lineHeight * 1 + lineHeight / 2).toFloat(), scroll.y, 0.001f)
    }
}
