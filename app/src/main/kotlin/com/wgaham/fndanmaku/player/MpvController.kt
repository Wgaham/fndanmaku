package com.wgaham.fndanmaku.player

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.view.Surface
import com.wgaham.fndanmaku.data.danmu.Diag
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** 播放信息浮窗里的一行（label + 已格式化好的值） */
/**
 * hwdec 的三档取值（2026-12-02），**顺序即浮窗里点击的降级顺序**：硬解码+ → 硬解码 → 软解码。
 *
 * 三档都保留自动降级：第一档是完整链路 `direct→copy→auto-safe`，第二档只是把 direct 摘掉、
 * 仍留 `auto-safe` 兜底（copy 起不来时自己退软解），第三档才是纯软解。
 * 这样"手动降一档"只是收窄范围，不会把 mpv 的自救能力一起关掉。
 *
 * 提到顶层是为了让 UI 层的 `HwdecMode` 直接引用，不必把 `MpvController` 的 companion 打开成 public
 * ——那边的注释解释了"为什么 direct 必须写在最前"，改动应该只发生在这一处。
 */
const val HWDEC_AUTO = "mediacodec,mediacodec-copy,auto-safe"
const val HWDEC_COPY_ONLY = "mediacodec-copy,auto-safe"
const val HWDEC_SOFT_ONLY = "no"

/** 信息浮窗里可点击的行（2026-12-02：目前只有「解码方式」的临时切换） */
enum class StatAction { CYCLE_HWDEC }

data class StatRow(val label: String, val value: String, val action: StatAction? = null)

/** 播放信息浮窗的一组（视频 / 音频 / 字幕 …） */
data class StatSection(val title: String, val rows: List<StatRow>)

/** 一条音轨/字幕轨（来自 mpv 的 track-list） */
data class MpvTrack(
    val id: Int,
    val type: String,
    val title: String,
    val lang: String,
    val selected: Boolean,
    /** 编码名（subrip/ass/ssa…）：字幕面板靠它判断"能不能调位置" */
    val codec: String = "",
)

/**
 * MPVLib 的唯一封装。全进程只有一个 mpv 实例，所以这里不持状态，只转发。
 *
 * 时钟：不搞事件订阅，200ms 轮询 time-pos 就够（DEVELOPMENT.md §5 也是这个口径）。
 *
 * @param anime4k 全局开关快照（设置页 → [com.wgaham.fndanmaku.data.store.PlayPrefs.anime4k]）。
 *   `vo`/`gpu-api`/`gpu-context`/`hwdec` **都是 init 前选项**，所以只能在构造时定，
 *   播放中改不了——这也是"开关放设置页、预设放播放页"这个分工的由来。
 *
 * ⚠️ 着色器链**不在这里挂**：要等 `play/info` 的 `video_stream` 到位才知道是不是 Hi10P / 4K
 * （见 `PlayerViewModel.applyAnime4kChain`）。早期版本在 init 里直接挂链，结果遇到 h264 10bit
 * 片源整机冻屏——那条路径连 4K 保护都来不及生效。
 */
class MpvController(
    private val context: Context,
    private val anime4k: Boolean = false,
) {

    private companion object {
        /** 时钟轮询间隔：位置/进度条只要这么细，再密也只是白唤醒主循环 */
        const val POLL_MS = 200L

        /** 每几个轮询周期重读一次 track-list（5 × 200ms = 1 秒） */
        const val TRACKS_EVERY_TICKS = 5

        /** Anime4K 后端自检的等待上限：起播 + vo 建立就该在 1~2 秒内完成 */
        const val BACKEND_CHECK_TIMEOUT_MS = 10_000L

        /** 与 assets/fonts 里 OTF 的 family name 一致 */
        const val BUNDLED_FONT_FAMILY = "Source Han Sans CN"

        /** lavf 里 mov/mp4/m4a/3gp/3g2/mj2 共用一套 demuxer，`file-format` 会一次列出全部 */
        val MOV_FAMILY = setOf("mov", "mp4", "m4a", "3gp", "3g2", "mj2")

        /**
         * 简体字幕标识（`selectPreferredSubtitle` 用，匹配前已 lowercase）。
         * 单独的 `sc` 用词边界，避免误伤 `script` 这类词；`jpsc` 里的 sc 不走词边界但也已单独列出。
         */
        private val SIMPLIFIED_TITLE = Regex("jpsc|简|chs|zh[-_]?cn|zh[-_]?hans|(^|[^a-z])sc([^a-z]|$)")

        /**
         * 视频输出驱动，ensureInit 的 `vo` 选项与重新挂 Surface 时重建 vo 都要用它。
         *
         * 2026-11-05 由 `gpu` 改 `gpu-next`（libplacebo）——零拷贝硬解（aimagereader）
         * 走 `gpu-context=android` 的 EGL，两条路径共用同一套 GLES。
         *
         * 之前这里写着"AAR 用 --disable-vulkan 编的"，**已实测推翻（2026-12-07）**：
         * `libmpv.so` 里有 `androidvk`（gpu-context 名）、`pl_vulkan_create` ×3、
         * `vkCreateInstance`、`shaderc` ×16、`glslang` ×8——Vulkan 与运行时 GLSL→SPIR-V
         * 都编进去了。所以 Anime4K 分支可以走 Vulkan（见 [GPU_CONTEXT_VK]）。
         */
        const val VO = "gpu-next"

        /** GLES 后端：默认路径用，零拷贝硬解只在这里成立 */
        const val GPU_CONTEXT_GL = "android"

        /**
         * Vulkan 后端（2026-12-07，仅 Anime4K 分支）。
         *
         * 为什么开滤镜必须换到它：`hwdec_aimagereader.c` 的 `init()` 第一行就是
         * `if (!ra_is_gl(hw->ra_ctx->ra)) return -1;`——零拷贝硬解硬性要求 OpenGL。
         * Vulkan 下不可能有 `mediacodec`（direct），只能 `mediacodec-copy`。
         * 反过来这条也更稳：GL 上跑 CNN 着色器有泛绿问题（mpv #18566，
         * `precision mediump sampler2D` 精度不够），SPIR-V 不存在这一层。
         */
        const val GPU_CONTEXT_VK = "androidvk"

        /**
         * 硬解链路：先 HW+（mediacodec direct，零拷贝），失败退 HW（copy 回系统内存），
         * 再退 mpv 的 auto-safe 逻辑，最后软解。
         *
         * 为什么必须显式写 `mediacodec`：`vd_lavc.c` 的 `hwdec_autoprobe_info[]` 里
         * `mediacodec` 只有 `HWDEC_FLAG_AUTO`，没有 `HWDEC_FLAG_WHITELIST`，
         * `auto` / `auto-safe` **永远不会**选到 direct。写完这个列表后
         * `auto-safe` 那一段其实只会选到 `mediacodec-copy`，留着是为了"列表走完仍失败
         * 就按 mpv 自己的判断来"，语义上兜一层。
         *
         * 解码期的失败（不是 init 失败）也会走 `force_fallback()` 推进到列表下一项，
         * 所以绿屏/花屏之外的解码错误能自动降级；`vd-lavc-software-fallback` 决定
         * 连续几帧失败才降，见 ensureInit。
         */
        const val HWDEC = HWDEC_AUTO

        /**
         * 硬解白名单。默认值是 `h264,vc1,hevc,vp8,vp9,av1,prores,...`（从 AAR 里 dump 出来的），
         * 缺 mpeg4/mpeg2video；番剧用不到那两个，但补上不花钱——FFmpeg 只为
         * h264/hevc/vp8/vp9/av1/mpeg2/mpeg4 提供了 mediacodec wrapper，写多了也只是不命中。
         */
        const val HWDEC_CODECS = "h264,hevc,vp8,vp9,av1,mpeg4,mpeg2video"
    }

    private var initialized = false
    /**
     * `@Volatile`（2026-11-17）：轮询已挪到后台线程（见 [startPolling]），
     * 这里由主线程写（play/seekTo）、轮询线程读并置空，必须保证可见性。
     */
    @Volatile
    private var pendingSeek: Double? = null
    /**
     * 轨道重读节流计数：轨道只在换集/挂外挂字幕时变，没必要跟着 200ms 的时钟全量重读
     * （每次 `readTracks()` 是 1+6N 次 JNI，4 条轨就是 25 次）。play() 会把它清零，
     * 换集后第一次轮询立刻重读，不会让面板显示上一集的轨道。
     */
    @Volatile
    private var tracksPollTick = 0
    private var pendingSurface: Surface? = null

    /** Surface 被摘掉过、还没重建 vo（见 attach/detach 的注释） */
    private var voDetached = false

    private val _position = MutableStateFlow(0f)
    val position: StateFlow<Float> = _position.asStateFlow()

    private val _duration = MutableStateFlow(0f)
    val duration: StateFlow<Float> = _duration.asStateFlow()

    private val _paused = MutableStateFlow(true)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _ended = MutableStateFlow(false)
    val ended: StateFlow<Boolean> = _ended.asStateFlow()

    private val _tracks = MutableStateFlow<List<MpvTrack>>(emptyList())
    val tracks: StateFlow<List<MpvTrack>> = _tracks.asStateFlow()

    /**
     * Anime4K 后端自检失败（2026-12-07）：开关要求 Vulkan，实际却没跑起来 → true。
     *
     * 为什么需要它：`gpu-context=androidvk` 起不来时 mpv 不会"换个后端继续"，而是
     * vo 直接失败——用户看到的是黑屏，且自己不可能猜到是设置项的锅。
     * UI 层收到后把全局开关关掉并提示一句，下次进播放页就回到默认链路。
     */
    private val _backendFallback = MutableStateFlow(false)
    val backendFallback: StateFlow<Boolean> = _backendFallback.asStateFlow()

    /** 自检只做一次（属性要等 vo 真正起来才非空，见 startPolling） */
    @Volatile
    private var backendVerified = false

    /** 本次起播的时间戳，自检超时用 */
    @Volatile
    private var playStartedAt = 0L

    fun ensureInit() {
        if (initialized) return
        MPVLib.create(context)
        // 选项必须在 init 之前设
        MPVLib.setOptionString("config", "no")
        MPVLib.setOptionString("vo", VO)
        if (anime4k) {
            // Anime4K 分支：Vulkan 后端 + 强制 copy（2026-12-07）。
            // 四件事绑在一起：① direct 在 Vulkan 下不可能成立（aimagereader 要求 GL）；
            // ② ArtCNN 走 LUMA 钩子，零拷贝的 external OES 没有 YUV 平面，压根绑不上；
            // ③ GL 上跑 CNN 有泛绿风险（mpv #18566）；④ shaderc 在 AAR 里，SPIR-V 能运行时生成。
            MPVLib.setOptionString("gpu-api", "vulkan")
            MPVLib.setOptionString("gpu-context", GPU_CONTEXT_VK)
            // 仍然留 auto-safe：copy 起不来时自己退软解，比黑屏好
            MPVLib.setOptionString("hwdec", HWDEC_COPY_ONLY)
        } else {
            // 默认路径，与历史行为一字不差：GLES + 零拷贝优先
            MPVLib.setOptionString("gpu-context", GPU_CONTEXT_GL)
            MPVLib.setOptionString("opengl-es", "yes")
            // 硬解链路见 HWDEC 注释；空值/失败由 mpv 自己降级，最后一定落到软解
            MPVLib.setOptionString("hwdec", HWDEC)
        }
        MPVLib.setOptionString("hwdec-codecs", HWDEC_CODECS)
        // 连续 3 帧解码失败才降级（默认 1 太敏感：网络流偶发一个坏包就把 HW+ 打回软解，
        // 又会因为"重新开解码器"卡一下）。3 是本 AAR 里 mpv 手册 §排查清单推荐值。
        MPVLib.setOptionString("vd-lavc-software-fallback", "3")
        // 播完停在最后一帧、不卸载文件。eof-reached 只在 keep-open 下才是稳定的 true
        // （默认会卸文件，属性随之退回 false），自动连播（C6）靠它触发
        MPVLib.setOptionString("keep-open", "yes")
        // 前向缓冲：上限 2 分钟，掉到 1.5 分钟就补（2026-11-26 定稿，历史见下）。
        //
        // 历史：mpv 默认 `cache-secs=3600000`（等于不限），实际只被 `demuxer-max-bytes=150MiB` 卡住，
        // 局域网两秒读满 150MiB 后停止读取，低码率（3~4 Mbps）算下来两次读盘间隔 5~7 分钟，
        // 正好越过 NAS 硬盘 5 分钟无 I/O 就休眠的阈值，于是看番时反复"休眠→唤醒"，起转还卡一下。
        //
        // 2026-11-14 曾把上限压到 120s，间隔确实 ≤2 分钟，但 mpv 的预读判据是"缓存秒数 < 上限就读"，
        // 没有低水位（`demuxer-hysteresis-*` 默认 0），结果变成**每几秒补几十 KB 的零碎读取**——
        // 硬盘虽然不休眠了，但磁头一直在做小 I/O，达不到"大块读"的意图。
        //
        // 现在用"高水位 2 分钟 + 低水位 1.5 分钟"：补到 120s 停手，一直不读，等播放消耗到 90s
        // 才一次性读回 30 秒的量（3~4 Mbps 约 13 MB，局域网一两秒读完）。
        // 停读时长 = cache-secs - hysteresis = **30 秒**，比 11-19 那版的 60 秒短一半。
        //
        // 为什么把低水位从 60s 抬到 90s（2026-11-26 用户实测 + 自己做的 TCP 实测）：
        // 停读那段时间连接上没有任何数据流动，nginx `send_timeout` / 中间设备的会话超时会把连接关掉；
        // 连接一断，ffmpeg 读到 EOF，demux 认为文件结束 → 假片尾 / 卡在暂停（见 PlayerViewModel.onEnded）。
        // 实测（原始 socket 读 1MB 后完全停止 recv，模拟 mpv 停手）：
        //   停读 10/20/45/**60** 秒 → 续读正常；停读 **70/80/90/120** 秒 → 续读几 MB 后 EOF，连接已被关。
        // 也就是说 60 秒正好踩在断开线上，余量只有 5~10 秒，抖一下就断（用户 19 分钟那次的来源）。
        // 抬到 90s 后停读 30 秒，离断点还有 40 秒余量。
        // 代价：块从 ~30 MB 降到 ~13 MB，补读从每 60 秒一次变成每 30 秒一次——仍是顺序大块读，
        // 周期 30s 远小于 NAS 5 分钟休眠阈值，"大块"的意图保住了，只是频率翻倍。
        // 浮窗验收：「缓存时长」应呈 2:00 ⇄ 1:30 的锯齿，「网络缓存速度」周期性出现几十 Mbps 尖峰。
        MPVLib.setOptionString("cache-secs", "120")
        MPVLib.setOptionString("demuxer-hysteresis-secs", "90")
        // 字节上限回到 libmpv 默认 150MiB（2026-11-19 用户要求，原显式抬到 256MiB）。
        // 显式写死而不是删掉这行，是为了不随 libmpv 版本默认值漂移。
        // 2 分钟窗口在 150MiB 下能撑到约 10.5 Mbps：低于这个码率时间先到、窗口完整 2:00；
        // 再高就是字节先满，实际窗口缩水（8 Mbps 实际约 2:37 ⇄ 1:00），但周期仍远小于 5 分钟休眠阈值。
        // 3~4 Mbps 的番剧完全不受影响。
        MPVLib.setOptionString("demuxer-max-bytes", "150MiB")
        // 后向（回拖复用）缓存收紧到 16MiB，并禁止前向富余额度捐给后向（2026-11-21）。
        //
        // 起因：进度条**向左**拖动后，浮窗「缓存时长」会显示远超 2:00 的值（用户实测发现）。
        // 这不是显示错，`demux/demux.c` 里 `ts_duration = queue->last_ts - base_ts`，
        // 而预读判据用的是同一个差值：
        //   `prefetch_more |= last_ts - base_ts < min_secs(120)`
        // 回拖进已缓存区间时走 `execute_cache_seek()`——只把 `reader_head`/`base_ts` 移到新位置，
        // **不会丢掉 seek 点之后的包**，于是差值变成「旧缓存末端 - 新位置」，可以非常大。
        // 差值大于 120s 时 mpv 认为前向很充裕，**完全不读盘**；要等差值掉到 hyst(60s) 才补，
        // 无 I/O 时长 = (差值 - 60s)。
        //
        // 默认后向上限 50MiB，且 `demuxer-donate-buffer=yes` 会把前向没用完的额度全借给后向：
        // 我们前向只占 30MB，后向可用 ≈ 50 + 119 ≈ 169MiB ≈ 6.7 分钟（3.5 Mbps），
        // 于是回拖后可能 5 分钟以上不读盘 → 正好让 NAS 硬盘休眠，回到这个配置要解决的问题上。
        //
        // 收紧到 16MiB 后：后向最多 ~37s（3~4 Mbps）。回拖一小段仍命中缓存秒回，
        // 拖得更远就必须低层 seek 重新读 → 立刻产生一次大块 I/O；最坏"假前向" 2:00 + 0:37。
        MPVLib.setOptionString("demuxer-max-back-bytes", "16MiB")
        MPVLib.setOptionString("demuxer-donate-buffer", "no")
        // ASS 特效字幕完整渲染
        MPVLib.setOptionString("sub-ass", "yes")
        MPVLib.setOptionString("sub-auto", "fuzzy")
        MPVLib.setOptionString("audio-client-name", "fndanmaku")
        MPVLib.setOptionString("input-default-bindings", "no")
        // 字体：assets/fonts 里的思源黑体首次启动释放到 filesDir/fonts，
        // mpv 的 sub-fonts-dir 要的是真实路径，读不了 APK 内的 asset
        val fontDir = File(context.filesDir, "fonts")
        installBundledFonts(fontDir)
        MPVLib.setOptionString("sub-fonts-dir", fontDir.absolutePath)
        // ASS 未指定字体（或指定字体缺失）时用这套，避免缺字方块
        MPVLib.setOptionString("sub-font", BUNDLED_FONT_FAMILY)
        // 纯文本字幕（SRT/VTT）字号：**先用 mpv 原生的 55 看效果**（2026-11-02 用户要求）。
        // 历史：2026-11-01 曾抬到 72，理由是手机上偏小；后来弹幕默认降到 48，这一项没跟着动，
        // 两边就对不上了。要调就改这个数（面板里的「字号 %」是 sub-scale 倍率，乘在这上面）。
        MPVLib.setOptionString("sub-font-size", "55")
        // debug 包把 mpv 自己的日志写到 filesDir（2026-12-08）。
        // 起因：Anime4K + h264 10bit 片源会整机冻屏，而这台机器的 logcat 可读窗口只有几十行，
        // Native 侧的报错根本捞不到。只有 debuggable 包才开，release 不受影响。
        if (isDebuggable()) {
            MPVLib.setOptionString("log-file", File(context.filesDir, "mpv.log").absolutePath)
            MPVLib.setOptionString("msg-level", "all=info")
        }
        MPVLib.init()
        initialized = true
        pendingSurface?.let { surface ->
            MPVLib.attachSurface(surface)
            pendingSurface = null
        }
    }

    /**
     * 换着色器链（2026-12-07）。空列表 = 卸载。
     *
     * `glsl-shaders` 是运行时属性，**即时生效、不重建 demuxer**，所以播放中切预设
     * 不会打断播放、也不会重新缓冲（这正是把预设切换放在播放页的前提）。
     * 分隔符是 `:`，Android 的绝对路径里没有冒号，安全。
     */
    fun setShaders(paths: List<String>) {
        if (!initialized) return
        MPVLib.setPropertyString("glsl-shaders", paths.joinToString(":"))
    }

    fun attach(surface: Surface) {
        ensureInit()
        MPVLib.attachSurface(surface)
        if (voDetached) {
            // 息屏/锁屏/切后台回来会拿到一个新 Surface，此时旧 vo 还抱着已经失效的
            // ANativeWindow：音频照常解码出声，画面一帧都送不出去（2026-11-04 用户报的
            // "有声音无画面"）。必须把 vo 重建一次，顺序照 mpv-android 自家 BaseMPVView：
            // attachSurface → force-window=yes → 重新设 vo。
            MPVLib.setPropertyString("force-window", "yes")
            MPVLib.setPropertyString("vo", VO)
            voDetached = false
        }
    }

    /** Surface 尺寸变化（含新建时）要同步给 mpv，否则 android gpu context 按旧尺寸出画 */
    fun setSurfaceSize(width: Int, height: Int) {
        if (!initialized || width <= 0 || height <= 0) return
        MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }

    fun detach() {
        if (!initialized) return
        // 顺序不能反：先把 vo 摘掉（否则 gpu context 会在 detachSurface 时拿到空窗口），
        // 再放掉 Surface。回来时由 attach() 把 vo 重建。
        MPVLib.setPropertyString("vo", "null")
        MPVLib.setPropertyString("force-window", "no")
        MPVLib.detachSurface()
        voDetached = true
    }

    /**
     * @param headers `http-header-fields` 的值，Authx 签名等塞这里
     * @param startSec 断点位置，文件加载后自动 seek 一次
     */
    fun play(url: String, headers: String, startSec: Double) {
        ensureInit()
        _ended.value = false
        _position.value = 0f
        _duration.value = 0f
        if (headers.isNotEmpty()) MPVLib.setPropertyString("http-header-fields", headers)
        pendingSeek = startSec.takeIf { it > 1.0 }
        // 换集后立刻重读一次轨道，别让字幕/音轨面板显示上一集的列表
        tracksPollTick = 0
        playStartedAt = SystemClock.elapsedRealtime()
        MPVLib.command("loadfile", url, "replace")
        // ⚠️ `loadfile` 不会重置 pause 属性：上一集播完时我们显式置过 pause=true（为了让图标正确），
        // 不清掉的话自动连播/换集进来的新文件会停在暂停态（2026-11-02 用户反馈）。
        setPaused(false)
    }

    fun seekTo(sec: Double) {
        pendingSeek = null
        MPVLib.command("seek", sec.toString(), "absolute")
    }

    /**
     * 断流恢复（2026-11-26）：重新 loadfile 同一个直链。
     *
     * 为什么不能用 [seekTo] 代替：目标落在 demux 缓存里时 mpv 走 `execute_cache_seek()`，
     * 只挪 reader 指针、**不重开 HTTP 连接**；而断流死掉的正是那条连接，结果就是
     * "seek 回去 → 播完缓存剩的几秒 → 又 EOF"。`loadfile` 会重建 demuxer 和 stream，
     * 是唯一能重新发 Range 请求的入口。
     *
     * 与 [play] 的区别：不清 `_position`/`_duration`（否则进度条会瞬间归零再跳回）。
     */
    fun reload(url: String, headers: String, startSec: Double) {
        if (!initialized) return
        if (headers.isNotEmpty()) MPVLib.setPropertyString("http-header-fields", headers)
        _ended.value = false
        pendingSeek = startSec.takeIf { it > 1.0 }
        tracksPollTick = 0
        playStartedAt = SystemClock.elapsedRealtime()
        MPVLib.command("loadfile", url, "replace")
        setPaused(false)
    }

    /**
     * 改 `hwdec` 档位（2026-12-02）。
     *
     * **不能配合 `loadfile` 用**：mpv 改 `hwdec` 本身就会重建视频解码器，再叠一次 loadfile 会
     * 重开 HTTP 连接、丢掉 demux 缓存，而且 `pendingSeek` 有时在新文件真正就位前就打到旧文件上，
     * 表现成"切完从头开始播"（2026-12-02 用户实测）。`video-reload` 只重新初始化视频轨，
     * 播放位置、缓存、暂停态都不动，也没有重连黑屏。
     */
    fun setHwdec(value: String) {
        if (!initialized) return
        MPVLib.setPropertyString("hwdec", value)
        MPVLib.command("video-reload")
    }

    /**
     * 当前**实际生效**的 hwdec（`hwdec-current`）：`mediacodec` / `mediacodec-copy` / `no`。     *
     * 降级循环要以它为准，不能以"上次设了什么"为准——自动链下设的是 `direct→copy→auto-safe`，
     * 而实际可能已经退到 copy 了，按设定值再"降一级"会原地不动。
     * 解码器重建中会返回空串，调用方需要自己兜底。
     */
    fun currentHwdec(): String =
        if (initialized) MPVLib.getPropertyString("hwdec-current").orEmpty() else ""

    fun setPaused(paused: Boolean) {
        MPVLib.setPropertyBoolean("pause", paused)
        _paused.value = paused
    }

    fun togglePause() = setPaused(!_paused.value)

    fun setSpeed(speed: Float) {
        // 弹幕/字幕跟随视频时间轴，倍速天然同步
        MPVLib.setPropertyDouble("speed", speed.toDouble())
    }

    // aid/sid 在 mpv 里是字符串型 choice 属性，用 setPropertyInt 会被静默拒绝，必须传字符串
    //
    // 两个切轨方法都顺手把 `tracksPollTick` 清零（2026-11-17）：轨道列表已经降到 1 秒重读一次，
    // 但面板里的**选中态**必须跟手（2026-11-11 用户明确要求），清零后下一轮轮询（≤200ms）立刻重读。
    fun selectAudio(id: Int) {
        MPVLib.setPropertyString("aid", id.toString())
        tracksPollTick = 0
    }

    fun selectSubtitle(id: Int) {
        MPVLib.setPropertyString("sid", id.toString())
        tracksPollTick = 0
    }

    /**
     * 起播自动择轨（2026-11-11 用户规则）。**与服务端 `subtitle_guid` 完全无关**：
     * 既不读它、也不写它（`play/record` 照旧原样回传），所以不会改动官方 App / 网页端的字幕选择。
     *
     * 优先级（只有两档，2026-11-11 用户改定）：
     * 1. `title` 里带简体标识（`jpsc` / `简日` / `简体` / `简中` / `chs` / `zh-cn` / `zh-hans` / 单独的 `sc`）
     * 2. 其次 `language` 是中文（`chi` / `zho` / `zh-*`，**含 `cht` / `zh-tw` / `zh-hk` 这些繁体**——
     *    用户明确表示繁体混进这一档无所谓，至少还是中文）
     * 3. 都没有 → **保持 mpv 自己选的默认轨**，这里不设置 `sid`
     *
     * 同分的取 mpv 轨道顺序靠前的（内嵌在外挂之前）。
     *
     * @return 选中的轨道 id；没有命中任何规则时返回 null（即保持默认）
     */
    fun selectPreferredSubtitle(): Int? {
        val subs = readTracks().filter { it.type == "sub" }
        if (subs.isEmpty()) return null
        var best: MpvTrack? = null
        var bestScore = 0
        for (t in subs) {
            val score = when {
                SIMPLIFIED_TITLE.containsMatchIn(t.title.lowercase()) -> 2
                isChineseLang(t.lang) -> 1
                else -> 0
            }
            if (score > bestScore) {
                best = t
                bestScore = score
            }
        }
        return best?.let {
            selectSubtitle(it.id)
            it.id
        }
    }

    private fun isChineseLang(raw: String): Boolean {
        val l = raw.trim().lowercase()
        if (l.isEmpty()) return false
        return l.startsWith("chi") || l.startsWith("zho") || l.startsWith("zh") || l == "chs" || l == "cht"
    }

    /**
     * 挂一条外挂字幕（本地文件）。
     * @param select true = 立刻切到这条；false = 仅注册（mpv 只在当前没选中任何字幕时才自动选）
     *
     * 必须在 `loadfile` 之后调用：`replace` 会把之前 sub-add 的外挂轨一起清掉（2026-11-02）。
     * 标题由这里指定，播放页字幕面板直接显示它，用户靠它区分多条外挂字幕。
     */
    fun addSubtitle(path: String, title: String, select: Boolean) {
        if (!initialized) return
        MPVLib.command("sub-add", path, if (select) "select" else "auto", title)
        // 新轨注册后轨道列表已经变了，让下一轮轮询立刻重读（见 selectAudio 的注释）
        tracksPollTick = 0
    }

    /**
     * 字幕字号倍率（1.0 = 原样）。用 `sub-scale` 而不是 `sub-font-size`：
     * 前者对**纯文本和 ASS 都生效**（ASS 只能整体缩放，样式/定位由脚本决定）。
     */
    fun setSubScale(scale: Float) = MPVLib.setPropertyDouble("sub-scale", scale.toDouble())

    /** 字幕纵向位置（%）：100 = 原位置。只对纯文本字幕有意义，ASS 的位置来自脚本 */
    fun setSubPos(pos: Float) = MPVLib.setPropertyDouble("sub-pos", pos.toDouble())

    /** 字幕时间偏移（秒，正数 = 字幕延后）。对 SRT/ASS 都生效，且不影响排版 */
    fun setSubDelay(sec: Double) = MPVLib.setPropertyDouble("sub-delay", sec)

    fun currentPosition(): Double = MPVLib.getPropertyDouble("time-pos") ?: 0.0

    /** 源视频高度（像素）。Anime4K 的 4K 拦截用它——`height` 在起播前是 null，那时返回 0 */
    fun videoHeight(): Int =
        if (initialized) MPVLib.getPropertyInt("height") ?: 0 else 0

    /** debug 包判定（mpv 日志只对 debuggable 包开，见 ensureInit） */
    private fun isDebuggable(): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0


    fun stop() {
        if (!initialized) return
        MPVLib.command("stop")
    }

    fun destroy() {
        if (!initialized) return
        runCatching { MPVLib.detachSurface() }
        runCatching { MPVLib.destroy() }
        initialized = false
    }

    /** 200ms 拉一次时间轴与轨道，顺带把断点 seek 补上 */
    /**
     * 时钟轮询：位置/时长/暂停/播完，200ms 一次。
     *
     * 2026-11-17 两项改动：
     * 1. **挪到 `Dispatchers.Default`**。以前跑在 `viewModelScope` 默认的 Main 上，
     *    每次循环十几个 `mpv_get_property` 是同步 JNI，主线程每秒被切进去 5 次。
     *    mpv 的 client API 本身线程安全，`MutableStateFlow` 也允许跨线程写，改线程没有副作用。
     * 2. **轨道降频到 1 秒一次**（`TRACKS_EVERY_TICKS`）。`readTracks()` 是全量重读，
     *    一集 4 条轨就是 25 次 JNI，而轨道只在换集/挂字幕时变——按 5Hz 读纯属白烧。
     */
    fun startPolling(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                val dur = MPVLib.getPropertyDouble("duration")
                if (dur != null && dur > 0) {
                    _duration.value = dur.toFloat()
                    pendingSeek?.let { target ->
                        pendingSeek = null
                        MPVLib.command("seek", target.toString(), "absolute")
                    }
                }
                MPVLib.getPropertyDouble("time-pos")?.let { _position.value = it.toFloat() }
                MPVLib.getPropertyBoolean("pause")?.let { _paused.value = it }
                MPVLib.getPropertyBoolean("eof-reached")?.let { _ended.value = it }
                verifyBackend()
                if (tracksPollTick % TRACKS_EVERY_TICKS == 0) _tracks.value = readTracks()
                tracksPollTick++
                delay(POLL_MS)
            }
        }
    }

    /**
     * Anime4K 后端自检（2026-12-07）。只在开滤镜时跑，且只判定一次。
     *
     * 判据是 `current-gpu-context`（`command.c` 里注册的只读属性）：
     * 期望 `androidvk`，实际若是 `android` 说明 Vulkan 没起来、被回落或压根没生效。
     * 这个属性在 vo 建好之前是空串，所以"还没读到就再等等"，超时（10 秒，局域网起播
     * 通常 1~2 秒）仍为空才判失败——宁可晚一点下结论，也不要在正常播放时误报。
     */
    private fun verifyBackend() {
        if (!anime4k || backendVerified) return
        val ctx = MPVLib.getPropertyString("current-gpu-context").orEmpty()
        if (ctx.isNotEmpty()) {
            backendVerified = true
            if (!ctx.contains("vk")) {
                Diag.log("anime4k: 后端自检失败 current-gpu-context=$ctx（期望 androidvk）")
                _backendFallback.value = true
            } else {
                Diag.log("anime4k: 后端自检通过 current-gpu-context=$ctx hwdec=${currentHwdec()}")
            }
            return
        }
        if (playStartedAt > 0 && SystemClock.elapsedRealtime() - playStartedAt > BACKEND_CHECK_TIMEOUT_MS) {
            backendVerified = true
            val vo = MPVLib.getPropertyString("current-vo").orEmpty()
            Diag.log("anime4k: 后端自检超时 current-gpu-context 为空，current-vo=$vo")
            // vo 也是空 → 渲染后端根本没起来；vo 有值但拿不到 context → 不猜，只记日志
            if (vo.isEmpty()) _backendFallback.value = true
        }
    }

    /** 把 assets/fonts 下的字体释放到 filesDir/fonts（已存在且非空就跳过，避免每次启动重写 8MB） */
    private fun installBundledFonts(dir: File) {
        if (!dir.exists() && !dir.mkdirs()) return
        val names = runCatching { context.assets.list("fonts") }.getOrNull().orEmpty()
        for (name in names) {
            val target = File(dir, name)
            if (target.length() > 0) continue
            runCatching {
                context.assets.open("fonts/$name").use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    /**
     * 播放信息：全部来自 mpv 运行时属性（2026-11-03）。
     *
     * 原则是"拿不到就不显示"——本机 mpv 版本对个别属性（如 DV profile、视频码率）可能返回 null，
     * 这时直接把那一行跳过，而不是显示 `null` 或者编一个值。
     */
    fun stats(fallbackFileSize: Long = 0L): List<StatSection> {
        if (!initialized) return emptyList()

        fun str(name: String): String? = MPVLib.getPropertyString(name)?.takeIf { it.isNotBlank() }
        fun int(name: String): Int? = MPVLib.getPropertyInt(name)?.takeIf { it > 0 }
        fun double(name: String): Double? = MPVLib.getPropertyDouble(name)?.takeIf { it > 0.0 }

        val sections = ArrayList<StatSection>()

        // ---------- 播放 ----------
        val hwdec = str("hwdec-current").orEmpty()
        // 分辨 direct / copy 是排查硬解实际生效模式的唯一可靠手段（配置值是链路，不是结果）
        val decode = when (hwdec) {
            "", "no" -> "软解码"
            "mediacodec" -> "硬解码+"
            "mediacodec-copy" -> "硬解码"
            else -> "硬解码（$hwdec）"
        }
        val fileSize = int("file-size") ?: fallbackFileSize.takeIf { it > 0 }
        sections += StatSection(
            "播放",
            listOfNotNull(
                StatRow("解码方式", decode, StatAction.CYCLE_HWDEC),
                str("file-format")?.let { StatRow("容器格式", containerLabel(it)) },
                fileSize?.let { StatRow("文件大小", formatSize(it.toLong())) },
                double("duration")?.let { StatRow("时长", formatDuration(it)) },
                str("demuxer")?.let { StatRow("解复用器", it) },
            ),
        )

        // ---------- 视频 ----------
        val gamma = str("video-params/gamma").orEmpty()
        val primaries = str("video-params/primaries").orEmpty()
        val dvProfile = str("video-params/dv-profile") ?: str("video-params/dolby-vision-profile")
        // 硬解（HW+ 零拷贝）时 mpv 根本拿不到真实像素格式：`video-params/pixelformat` 报的是
        // **硬件表面名**（mediacodec），`video-format` 兜底也是同一个名字，直接显示就成了
        // "像素格式 mediacodec"（2026-11-14 修正）。按"拿不到就不显示"的约定整行跳过；
        // `mediacodec-copy` 会把帧拷回内存，此时报的是真实格式（yuv420p10le 等），照常显示。
        val pixelFormat = (str("video-params/pixelformat") ?: str("video-format"))
            ?.takeIf { it != "mediacodec" && it != hwdec }
        val videoRows = ArrayList<StatRow>()
        val codecDesc = str("video-codec")
        codecDesc?.let { videoRows += StatRow("编码", it) }
        val w = int("video-params/w")
        val h = int("video-params/h")
        if (w != null && h != null) {
            // 有显示尺寸（做了 anamorphic 校正）时一并写出来
            val dw = int("video-params/dw")
            val dh = int("video-params/dh")
            val suffix = if (dw != null && dh != null && (dw != w || dh != h)) "（显示 $dw×$dh）" else ""
            videoRows += StatRow("分辨率", "$w×$h$suffix")
        }
        (double("container-fps") ?: double("estimated-vf-fps"))?.let {
            videoRows += StatRow("帧率", trimNum(it) + " fps")
        }
        videoRows += StatRow("动态范围", dynamicRangeLabel(gamma, primaries, dvProfile))
        pixelFormat?.let { videoRows += StatRow("像素格式", it) }
        // 位深只从**真实像素格式名**取（`yuv420p10le` / `p010` / `nv12`…）。
        // HW+ 零拷贝下 mpv 只给硬件表面名（mediacodec）、拿不到像素格式 → 这一行直接不显示。
        //
        // 2026-12-02 删掉了原来"从 `video-codec` 的 profile 名反推"的兜底（`hevc (Main 10)` → 10）：
        // profile 只描述编码档次，跟**实际输出位深**经常对不上（HW+ 下更是由解码器/输出面决定），
        // 用户实测多次不准。这个面板是拿来看真实情况的，拿不到就不显示，不猜。
        pixelFormat?.let { bitDepthOf(it) }?.let { videoRows += StatRow("位深", "$it bit") }
        str("video-params/colormatrix")?.let { videoRows += StatRow("色彩矩阵", it) }
        str("video-params/colorlevels")?.let { videoRows += StatRow("量化范围", it) }
        (double("video-bitrate") ?: double("video-bitrate-avg"))?.let {
            videoRows += StatRow("码率", formatBitrate(it))
        }
        if (videoRows.isNotEmpty()) sections += StatSection("视频", videoRows)

        // ---------- 音频（当前选中轨道）----------
        val audioRows = ArrayList<StatRow>()
        currentTrack("audio")?.let { t ->
            audioRows += StatRow("轨道", trackLabel(t))
        }
        str("audio-codec")?.let { audioRows += StatRow("编码", it) }
        int("audio-params/channel-count")?.let { audioRows += StatRow("声道数", channelLabel(it)) }
        int("audio-params/samplerate")?.let { audioRows += StatRow("采样率", "${trimNum(it / 1000.0)} kHz") }
        str("audio-params/format")?.let { audioRows += StatRow("采样格式", it) }
        double("audio-bitrate")?.let { audioRows += StatRow("码率", formatBitrate(it)) }
        if (audioRows.isNotEmpty()) sections += StatSection("音频", audioRows)

        // ---------- 字幕（当前选中轨道）----------
        val subRows = ArrayList<StatRow>()
        currentTrack("sub")?.let { t ->
            subRows += StatRow("轨道", trackLabel(t))
            subRows += StatRow("格式", t.codec.ifBlank { "未知" })
            if (str("current-tracks/sub/external") == "yes") subRows += StatRow("来源", "外挂字幕")
        }
        if (subRows.isNotEmpty()) sections += StatSection("字幕", subRows)

        // ---------- 其他 ----------
        val miscRows = ArrayList<StatRow>()
        int("decoder-frame-drop-count")?.let { miscRows += StatRow("解码丢帧", "$it 帧") }
        int("mistimed-frame-count")?.let { miscRows += StatRow("时间戳异常帧", "$it 帧") }
        // 网络缓存速度（2026-11-17）：**故意不走 double()**。那个助手把 0 过滤成 null，
        // 而 `cache-speed` 是"最近 1 秒窗口读到的字节数"——缓存补满、demux 停手时值就是 0，
        // 一过滤整行就凭空消失，5s 刷新后又在下一轮冒出来。
        // 0 本身就是有效信息（当前没在读盘），直接显示 0 bps 比藏行更好读。
        MPVLib.getPropertyDouble("cache-speed")?.let {
            miscRows += StatRow("网络缓存速度", formatBitrate(it * 8))
        }
        // 前向缓存时长（`queue->last_ts - base_ts`）。正常播放应走 2:00 ⇄ 1:30 锯齿：
        // 2:00 停读 → 掉到 1:30 补回 2:00（停读 30 秒，见 ensureInit 里为什么不是 1:00）。
        // 一直贴着 2:00 说明预读判据没吃上 hysteresis，
        // 一直往下掉说明没在读盘（这时该看上一行的速度）。
        // 进度条**向左**拖后会短暂大于 2:00：mpv 会复用后向缓存，此时前向数据 = 旧缓存末端 - 新位置。
        // 后向上限已收紧到 16MiB（见 ensureInit 注释），所以这个"超限"最多是 2:00 + 约 37s，
        // 而且超出部分不会让 mpv 长时间不读盘。若看到 4~7 分钟，说明 donate / max-back 又被放开了。
        double("demuxer-cache-duration")?.let { miscRows += StatRow("缓存时长", formatDuration(it)) }
        // 这里原来还有一行「硬件解码器」= `hwdec-current` 原值，但它和上面「播放 → 解码方式」
        // 是同一个属性（那边已经翻译成"硬解码+"），重复且只显示 mediacodec，已删（2026-11-14）
        if (miscRows.isNotEmpty()) sections += StatSection("其他", miscRows)

        return sections
    }

    /** 当前选中的音轨/字幕轨（mpv 0.36 的 `current-tracks`；老版本回落 track-list） */
    private fun currentTrack(type: String): MpvTrack? {
        val id = MPVLib.getPropertyInt(if (type == "audio") "aid" else "sid")
        val list = readTracks().filter { it.type == type }
        if (id != null && id > 0) list.firstOrNull { it.id == id }?.let { return it }
        return list.firstOrNull { it.selected } ?: list.firstOrNull()
    }

    private fun trackLabel(t: MpvTrack): String {
        val title = t.title.ifBlank { if (t.id > 0) "#${t.id}" else "" }
        return when {
            title.isNotBlank() && t.lang.isNotBlank() -> "$title（${t.lang}）"
            title.isNotBlank() -> title
            else -> "未知"
        }
    }

    private fun dynamicRangeLabel(gamma: String, primaries: String, dvProfile: String?): String {
        val dv = dvProfile?.takeIf { it != "no" && it.isNotBlank() }
        return when {
            dv != null -> "HDR（Dolby Vision profile $dv）"
            gamma == "pq" -> "HDR10（PQ）"
            gamma == "hlg" -> "HLG"
            primaries == "bt.2020" -> "HDR（BT.2020）"
            else -> "SDR"
        }
    }

    /**
     * 从 pixelformat 猜位深：`yuv420p10le` / `p010` / `p016` 这类名字里的数字。
     *
     * 匹配具体深度标记，**不能用 `contains("12")` 这种粗暴写法**：`nv12` 是 8bit，但名字里带 12。
     */
    private fun bitDepthOf(pixelFormat: String): Int? {
        val f = pixelFormat.lowercase()
        return when {
            Regex("p0?16|16le|16be").containsMatchIn(f) -> 16
            Regex("p0?12|12le|12be").containsMatchIn(f) -> 12
            Regex("p0?10|10le|10be").containsMatchIn(f) -> 10
            f.startsWith("nv12") || f.startsWith("nv21") || f.startsWith("yuv") || f.startsWith("yuva") ||
                f.startsWith("rgb") || f.startsWith("bgr") || f.startsWith("gray") || f.startsWith("nv") -> 8
            else -> null
        }
    }

    private fun channelLabel(n: Int): String = when (n) {
        1 -> "1（单声道）"
        2 -> "2（立体声）"
        6 -> "6（5.1）"
        8 -> "8（7.1）"
        else -> n.toString()
    }

    private fun trimNum(v: Double): String =
        if (v == v.toInt().toDouble()) v.toInt().toString() else String.format("%.3f", v).trimEnd('0').trimEnd('.')

    private fun formatBitrate(bitsPerSecond: Double): String = when {
        bitsPerSecond >= 1_000_000 -> String.format("%.1f Mbps", bitsPerSecond / 1_000_000)
        bitsPerSecond >= 1_000 -> String.format("%.0f kbps", bitsPerSecond / 1_000)
        else -> String.format("%.0f bps", bitsPerSecond)
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.2f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format("%.0f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatDuration(sec: Double): String {
        val t = sec.toInt()
        val h = t / 3600
        val m = (t % 3600) / 60
        val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /**
     * `file-format` 归一（2026-11-10）。
     *
     * mpv 这个属性来自 libavformat 的**格式名列表**，mp4 系实测回的是
     * `mov,mp4,m4a,3gp,3g2,mj2`（同一套 demuxer 覆盖所有这些后缀），
     * 直接塞进浮窗里又长又难读。这里按家族收敛成一个名字：
     * 命中已知家族给家族名，否则取第一个 token 大写（avi / flv / mpegts 这些本来就是单词）。
     */
    private fun containerLabel(raw: String): String {
        val tokens = raw.lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return raw.trim()
        val set = tokens.toSet()
        return when {
            // mov/mp4/m4a/3gp/mj2 共用一套 demuxer，统一按 MP4 显示（浮窗里"解复用器"那行另有原始值）
            set.any { it in MOV_FAMILY } -> "MP4"
            "matroska" in set -> "MKV"
            "webm" in set -> "WebM"
            "mpegts" in set -> "TS"
            "asf" in set -> "ASF"
            else -> tokens.first().uppercase()
        }
    }

    private fun readTracks(): List<MpvTrack> {
        val count = MPVLib.getPropertyInt("track-list/count") ?: return emptyList()
        val list = ArrayList<MpvTrack>(count)
        for (i in 0 until count) {
            val type = MPVLib.getPropertyString("track-list/$i/type") ?: continue
            list += MpvTrack(
                id = MPVLib.getPropertyInt("track-list/$i/id") ?: continue,
                type = type,
                title = MPVLib.getPropertyString("track-list/$i/title").orEmpty(),
                lang = MPVLib.getPropertyString("track-list/$i/lang").orEmpty(),
                selected = MPVLib.getPropertyBoolean("track-list/$i/selected") ?: false,
                codec = MPVLib.getPropertyString("track-list/$i/codec").orEmpty(),
            )
        }
        return list
    }
}
