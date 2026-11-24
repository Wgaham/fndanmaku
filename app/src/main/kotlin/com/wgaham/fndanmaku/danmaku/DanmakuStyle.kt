package com.wgaham.fndanmaku.danmaku

/**
 * 弹幕样式与画布参数（DEVELOPMENT.md §6.2）。
 * 默认值即"不改设置"时的效果；改任何一项只需重跑一次 DanmakuPlanner（纯计算，不出文件）。
 */
data class DanmakuStyle(
    /** 基准字号，PlayResY = 1080 下的像素值。42 → 72 太大，最终定 48（2026-11-01） */
    val fontSize: Int = 48,
    /** 1f = 不透明；0.3f ≈ 很淡 */
    val opacity: Float = 1f,
    /** 滚动弹幕可用高度占比（0.25 / 0.5 / 0.75 / 1.0），顶部/底部固定弹幕不受限 */
    val areaRatio: Float = 1f,
    /** 同屏滚动弹幕上限，限制轨道条数 */
    val density: Int = 30,
    /** 只用于日志/排查；实际字体由渲染层从 filesDir/fonts 加载 */
    val fontFamily: String = "Source Han Sans CN",
    val outline: Float = 2f,
) {
    companion object {
        /** 虚拟画布固定 1920x1080，渲染层按 View 实际尺寸缩放 */
        const val PLAY_RES_X = 1920
        const val PLAY_RES_Y = 1080
        /** 滚动单条从右滚到左的基础时长（秒） */
        const val ROLL_SECONDS = 12f
        /**
         * 顶部/底部固定弹幕停留时长（秒），按字数分两档（2026-11-11 用户规则）：
         * ≤ [FIXED_SHORT_MAX_CHARS] 个字符用短的，长句用长的。短句少占轨道，密集时能多显示几条。
         */
        const val FIXED_SHORT_SECONDS = 3f
        const val FIXED_LONG_SECONDS = 4f

        /** 长短句分界的字符数（按码点算，一个中文 = 1；emoji 代理对也算 1） */
        const val FIXED_SHORT_MAX_CHARS = 7

        /**
         * 顶部固定弹幕最多同时占几行（2026-11-17 用户定）。
         * 原来是上下各 3 行，顶部三行常被弹幕长期占满，滚动弹幕能用的区域被压得太小。
         */
        const val FIXED_TOP_LINES = 2

        /** 底部固定弹幕最多同时占几行（2026-11-17 用户定，只留 1 行） */
        const val FIXED_BOTTOM_LINES = 1

        /**
         * 顶部弹幕的**冷却时间**（2026-11-17 用户定，取代原来的 10s 周期窗口）。
         *
         * 一条顶部弹幕显示完之后，它占的那一行至少空这么多秒才接受下一条顶部弹幕——
         * 空出来的这段时间交给滚动弹幕去用，于是顶部行变成"顶部 → 滚动 → 顶部"的交替占用，
         * 而不是被顶部弹幕长期霸占。冷却只作用于顶部，底部那 1 行不受限。
         *
         * ⚠️ **必须 ≥ [SCROLL_GUARD_SECONDS]**。冷却比避让短的话，顶部弹幕会以更短的间隔
         * 反复回来，滚动弹幕永远等不到一个完整的空窗，结果是"顶部挤满、滚动一条也进不来"。
         * 实测（`192100007` 这集 1796 条）：冷却 5s 时滚动只拿到顶部两行 220 条，
         * 冷却 10s 时是 330 条，而顶部保留条数只从 155 掉到 121。
         */
        const val TOP_COOLDOWN_SECONDS = 10f

        /**
         * 滚动弹幕对顶部弹幕的**避让时长**（2026-11-17 用户定）。
         *
         * 一条滚动弹幕入场后，它所在的行在这段时间内不接受顶部弹幕。
         * 之所以能比整条滚动时长（[ROLL_SECONDS] = 12s）短，是因为顶部弹幕是**居中**的、宽度有限，
         * 而滚动弹幕从右往左走：入场 10 秒时它已经在屏幕最左侧（左边缘 x≈70），
         * 与居中的顶部弹幕（宽度 ≤1200 时左边缘 ≥360）基本不再重叠。
         * 取 10s 是按"顶部弹幕宽 1200"算的保守值，再短就要开始压字了。
         */
        const val SCROLL_GUARD_SECONDS = 10f
        /**
         * 行高 = fontSize × 该系数。1.45 太松、1.0 又贴得太死，取中间值 1.15（2026-11-01 用户反馈）
         */
        const val LINE_HEIGHT_FACTOR = 1.15f

        /** 默认字号（PlayResY = 1080 下） */
        const val DEFAULT_FONT_SIZE = 48

        /**
         * 随包内置字体的相对路径（相对 `filesDir`，首次启动由 `MpvController.installBundledFonts`
         * 从 assets 释放）。渲染层（`DanmakuView`）和测量层（`PlayerViewModel` 算弹幕宽度）
         * **必须用同一个字体**，否则入轨判定按的宽度和画出来的宽度对不上，密集处会叠字。
         */
        const val FONT_FILE_RELATIVE = "fonts/SourceHanSansCN-Regular.otf"
    }
}
