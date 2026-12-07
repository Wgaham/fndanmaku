package com.wgaham.fndanmaku.ui.player

import android.content.Context
import android.os.SystemClock
import android.graphics.Paint
import android.graphics.Typeface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.danmaku.DanmakuEntry
import com.wgaham.fndanmaku.danmaku.DanmakuPlanner
import com.wgaham.fndanmaku.danmaku.DanmakuStyle
import com.wgaham.fndanmaku.data.danmu.AnimeItem
import com.wgaham.fndanmaku.data.danmu.BangumiEpisode
import com.wgaham.fndanmaku.data.danmu.DanmuMapping
import com.wgaham.fndanmaku.data.danmu.DanmuRepo
import com.wgaham.fndanmaku.data.danmu.Diag
import com.wgaham.fndanmaku.data.danmu.DanmakuItem
import com.wgaham.fndanmaku.data.store.DanmuPrefs
import com.wgaham.fndanmaku.data.store.PlayPrefs
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.data.store.Settings
import com.wgaham.fndanmaku.data.store.SubPrefs
import com.wgaham.fndanmaku.data.store.SubtitleStore
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.PlayInfo
import com.wgaham.fndanmaku.data.fnos.StreamInfo
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.data.fnos.SubtitleStream
import com.wgaham.fndanmaku.player.Anime4kPreset
import com.wgaham.fndanmaku.player.HWDEC_AUTO
import com.wgaham.fndanmaku.player.HWDEC_COPY_ONLY
import com.wgaham.fndanmaku.player.HWDEC_SOFT_ONLY
import com.wgaham.fndanmaku.player.MpvController
import com.wgaham.fndanmaku.player.MpvTrack
import com.wgaham.fndanmaku.player.StatSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * 解码档位（2026-12-02）。
 *
 * 只用于信息浮窗里的**临时**切换：解决"解码器不报错但画面错"（绿屏/花屏/色块）这种
 * 自动降级链管不到的情况。**不持久化**——退出播放页即回 [AUTO]，
 * 因为场景是"这一部片有问题"，而不是"这台机器要一直软解"（4K HEVC 软解多半跑不动）。
 */
enum class HwdecMode(val value: String) {
    AUTO(HWDEC_AUTO),
    COPY(HWDEC_COPY_ONLY),
    SOFT(HWDEC_SOFT_ONLY),
}

data class PlayerUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val position: Float = 0f,
    val duration: Float = 0f,
    val paused: Boolean = true,
    val ended: Boolean = false,
    val speed: Float = 1f,
    val tracks: List<MpvTrack> = emptyList(),
    /** 顶部标题：番剧名 · 第 N 集 · 单集标题（电影只有标题） */
    val title: String = "",
    /** 番剧名（选集浮窗的标题），电影时为空 */
    val seriesTitle: String = "",
    /** 本季选集（选集抽屉 / 下一集用）；电影或拿不到季时为空 */
    val episodes: List<PlayListItem> = emptyList(),
    /** 当前集在 episodes 里的下标，-1 表示没找到 */
    val currentIndex: Int = -1,
    /** 本季 guid（`play/info` 的 `parent_guid`），选集浮窗每次打开时用它重拉最新状态（2026-12-01） */
    val seasonGuid: String = "",
    /** 弹幕匹配结果：0 表示未匹配 */
    val danmuEpisodeId: Int = 0,
    /** 弹幕面板里显示的一行说明（命中来源 / 条数 / 失败原因） */
    val danmuStatus: String = "",
    /** 已经有可用映射（未匹配时面板会露出「手动匹配」入口） */
    val danmuMatched: Boolean = false,
    val danmuLoading: Boolean = false,
    /** 弹幕开关：关 = secondary-sid 置 0，不重转 */
    val danmuEnabled: Boolean = true,
    /**
     * 当前生效的时间轴偏移（match 的 shift + 手动校准）。
     * ⚠️ **数值越大弹幕越早出现**（规划里是 `timeSec - shift`），与字幕 `sub-delay` 的正负方向相反。
     * UI 上不暴露符号，弹幕面板是「提前 / 延后」两个按钮（2026-12-02）。
     */
    val danmuShift: Float = 0f,
    val danmuFontSize: Int = 48,
    val danmuOpacity: Float = 1f,
    /** 顶部固定弹幕开关 */
    val danmuTop: Boolean = true,
    /** 底部固定弹幕开关 */
    val danmuBottom: Boolean = true,
    val danmuArea: Float = 1f,
    val danmuDensity: Int = 30,
    /** 排好位置的弹幕（自绘层直接消费），样式/校准变了就整个换掉 */
    val danmuPlan: List<DanmakuEntry> = emptyList(),
    /** 外挂字幕状态行（字幕面板顶部显示）：载入中 / 已加载几条 / 失败 */
    val subtitleNote: String = "",
    /** 字幕字号倍率，1.0 = 原样（全局偏好，mpv `sub-scale`，SRT/ASS 都生效） */
    val subScale: Float = 1f,
    /** 字幕纵向位置，100 = 原位置（只对纯文本字幕有效，ASS 由脚本定位） */
    val subPos: Float = 100f,
    /** 本集字幕时间偏移（秒，正数 = 字幕延后），按单集存 */
    val subDelay: Float = 0f,
    /** >0 = 正在自动连播倒计时（C6），值就是剩余秒数；0 = 没有倒计时 */
    val autoNextIn: Int = 0,
    /** 非 null = 手动匹配浮层打开（D3） */
    val manual: DanmuManualState? = null,
    /** 自动连播开关（E1 播放偏好）：关掉后播完停在最后一帧 */
    val autoNextEnabled: Boolean = true,
    /**
     * >0 = 本次起播是从这个秒数续播的，左下角「继续播放 / 从头开始」提示卡正在显示；
     * 0 = 不显示（没有断点、已经在片头、用户点了「从头开始」或 3s 到了自动收）
     */
    val resumeFrom: Float = 0f,
    /** 信息浮窗里的解码档位（临时，不持久化）；[HwdecMode.AUTO] = 走 HWDEC 那条自动降级链 */
    val hwdecMode: HwdecMode = HwdecMode.AUTO,
    /**
     * Anime4K 全局开关（设置页 →「Anime4K 放大」）。关着时播放页不显示入口——
     * 那条链路要 Vulkan + copy 解码，没开关却露出按钮只会让人切了却看不到效果。
     */
    val anime4kEnabled: Boolean = false,
    /** 当前预设，切换即时生效（只改 `glsl-shaders`，不重建播放器） */
    val anime4kPreset: Anime4kPreset = Anime4kPreset.OFF,
    /**
     * 本片源不能加载 Anime4K 的原因（非 null 时面板整体置灰）。
     *
     * 目前两条：`4K 及以上不适用`、`10bit（Hi10P）片源不适用`——后者是硬性排除，
     * 见 `applyAnime4kChain` 的注释（实测会整机冻屏）。
     */
    val anime4kSkipReason: String? = null,
) {
    val hasNext: Boolean get() = currentIndex in 0 until episodes.size - 1
}

/** 手动匹配浮层的状态：搜番剧 → 选番剧 → 选集 */
data class DanmuManualState(
    val keyword: String = "",
    val searching: Boolean = false,
    val animes: List<AnimeItem> = emptyList(),
    val selected: AnimeItem? = null,
    val episodes: List<BangumiEpisode> = emptyList(),
    val loadingEpisodes: Boolean = false,
    val error: String? = null,
)

class PlayerViewModel(
    private val appContext: Context,
    private val repo: FnosRepo,
    private val danmuRepo: DanmuRepo,
    private val settings: Settings,
    private val subtitleStore: SubtitleStore,
    private val controller: MpvController,
    initialItemGuid: String,
) : ViewModel() {

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    /** 换集后当前播放的条目 guid（选集/下一集会改它），上报也用它 */
    private var itemGuid: String = initialItemGuid
    private var playInfo: PlayInfo? = null
    private var reportJob: Job? = null
    private var prepareJob: Job? = null
    private var danmuJob: Job? = null
    private var autoNextJob: Job? = null
    private var subtitleJob: Job? = null

    // ---- 弹幕运行时状态（不放进 UI state，改一次重转一次） ----
    private var prefs = DanmuPrefs()
    private var danmuItems: List<DanmakuItem> = emptyList()
    /** match 给的初始偏移 */
    private var baseShift = 0.0
    /** 用户 ±0.5s 的校准，**按单集**持久化（2026-11-01 用户要求：不复用到整季） */
    private var shiftOverride = 0.0
    private var lastFileName = ""

    /** 当前集的刮削季号/集号，只用来在弹幕面板里显示"匹配的是第几季第几集"（2026-11-05） */
    private var curSeasonNumber = 0
    private var curEpisodeNumber = 0

    /** 起播时 stream 返回的文件字节数，播放信息浮窗兜底用（mpv 的 file-size 某些源拿不到） */
    private var lastFileSize = 0L

    /** 当前这集的直链与请求头（断流恢复要重发一次 loadfile，见 [recoverFromStall]） */
    private var lastUrl: String? = null
    private var lastHeaders = ""
    private var lastSubs: List<SubtitleStream> = emptyList()

    /**
     * 断流恢复次数，[RECOVER_RESET_MS] 内再次断流才算"恢复失败"累加。
     * 单集内正常播放（间隔以分钟计）每次都是第 1 次，不会被上限挡住。
     */
    private var stallRecoveries = 0
    private var lastRecoverAt = 0L
    /** 已经被判为"网络中断"：此时 mpv 停在 EOF，普通 togglePause 不会有任何效果 */
    private var stalled = false
    /** 本次暂停的开始时刻（`elapsedRealtime`），未暂停时为 0 */
    private var pauseStartedAt = 0L

    /** 10bit 片源：链要等 `hwdec-current` 确认硬解后才挂（见 [applyAnime4kChain]） */
    private var pendingChainForHwCheck = false

    /**
     * 弹幕文字宽度测量（2026-11-17）。
     *
     * 之前 `DanmakuPlanner.plan` 用默认的 `estimateWidth`（ASCII 0.55em / CJK 1em）估算，
     * 而 `DanmakuView` 是拿思源黑体真画出来的：估算偏大或偏小时，**入轨判定与滚动速度
     * 都按错的宽度算**，密集处会叠字、稀疏处又会留一大截白。
     *
     * 字体必须和渲染层同一份（[DanmakuStyle.FONT_FILE_RELATIVE]），否则等于白量。
     * 文件读不到就退回系统默认字体——那种情况下 `DanmakuView` 也退回了同一个，两边仍然一致。
     */
    private val measurePaint: Paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val f = File(appContext.filesDir, DanmakuStyle.FONT_FILE_RELATIVE)
            typeface = if (f.exists()) {
                runCatching { Typeface.createFromFile(f) }.getOrDefault(Typeface.DEFAULT)
            } else {
                Typeface.DEFAULT
            }
        }
    }

    /** `Paint` 不是线程安全的，而 `replan()` 跑在 `Dispatchers.Default` 上，这里串行化 */
    private fun measureDanmakuText(text: String, fontSize: Int): Float =
        synchronized(measurePaint) {
            val size = fontSize.toFloat()
            if (measurePaint.textSize != size) measurePaint.textSize = size
            measurePaint.measureText(text)
        }

    /** 播放信息浮窗的数据源：全部实时从 mpv 属性读，UI 不碰 MPVLib */
    fun stats(): List<StatSection> = controller.stats(lastFileSize)

    /** 视频高度（像素），4K 判定用；还没起播时是 0 */
    fun videoHeight(): Int = controller.videoHeight()

    /**
     * 切换 Anime4K 预设（2026-12-07）。
     *
     * 只改 `glsl-shaders`——它是 mpv 的运行时属性，**即时生效、不重建 demuxer**，
     * 所以切预设不会打断播放、也不会重新缓冲。这是把入口放在播放页的前提。
     *
     * 预设同时写回设置（`PlayPrefs.anime4kPreset`），下次进播放页沿用同一个效果。
     * 落盘 IO 放 IO 线程：`pathsOf` 首次可能真要拷文件。
     */
    fun setAnime4kPreset(preset: Anime4kPreset) {
        if (!_state.value.anime4kEnabled || _state.value.anime4kPreset == preset) return
        _state.update { it.copy(anime4kPreset = preset) }
        AppContainer.anime4kPreset = preset
        // 本片源被判为"不适用"时只记住选择、不挂链：挂上去要么白烧算力（4K），
        // 要么直接把播放器拖死（Hi10P，见 applyAnime4kChain）
        if (_state.value.anime4kSkipReason == null) {
            viewModelScope.launch(Dispatchers.IO) {
                val paths = if (preset == Anime4kPreset.OFF) emptyList()
                else runCatching { AppContainer.shaderStore.pathsOf(preset) }.getOrDefault(emptyList())
                controller.setShaders(paths)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val p = settings.playPrefs()
                settings.setPlayPrefs(p.copy(anime4kPreset = preset.name))
            }
        }
    }

    /**
     * 按片源信息决定要不要挂 Anime4K 链（2026-12-08）。
     *
     * 为什么挪到这里：着色器链早期是在 `MPVLib.init` 里就挂上的，那时还不知道放的是什么片。
     * 实测 **h264 10bit（Hi10P）会整机冻屏**，而 **10bit HEVC 硬解完全正常**（用户实测），
     * 所以问题不在"10bit"本身，而在"**软解**出来的 10bit 帧"再进 Vulkan + CNN 链。
     * 4K 同理（本来就不该挂）。
     *
     * 判据分两层：
     * - 静态（`play/info` 的 `video_stream`）：`height >= 2160` 直接否掉；
     * - 动态（`hwdec-current`）：10bit 片源**先不挂**，等起播后确认是硬解才挂；
     *   软解（`no`）则整片跳过。Hi10P 永远是软解，所以这条自动覆盖它，
     *   不用再按 codec 名特判。
     *
     * 8bit 不受影响：一直立即挂链，不做额外等待。
     */
    private fun applyAnime4kChain(stream: StreamInfo?) {
        if (!_state.value.anime4kEnabled) return
        val vs = stream?.video_stream
        if (vs != null && vs.height >= 2160) {
            skipAnime4k("4K 及以上不适用", vs.codec_name, vs.bit_depth, vs.width, vs.height)
            return
        }
        // 10bit：起播后看 hwdec-current 再定（软解会冻屏，见上面注释）
        if (vs != null && vs.bit_depth >= 10) {
            pendingChainForHwCheck = true
            _state.update { it.copy(anime4kSkipReason = null) }
            controller.setShaders(emptyList())
            Diag.log("anime4k: 10bit 片源（${vs.codec_name} ${vs.bit_depth}bit），等硬解确认后再挂链")
            return
        }
        loadAnime4kChain(vs?.codec_name, vs?.bit_depth ?: 0, vs?.width ?: 0, vs?.height ?: 0)
    }

    private fun skipAnime4k(reason: String, codec: String?, depth: Int, w: Int, h: Int) {
        _state.update { it.copy(anime4kSkipReason = reason) }
        controller.setShaders(emptyList())
        Diag.log("anime4k: 跳过 —— $reason codec=$codec depth=${depth}bit ${w}x$h")
    }

    /** 真正挂链（预设为「关闭」时等于不挂） */
    private fun loadAnime4kChain(codec: String?, depth: Int, w: Int, h: Int) {
        _state.update { it.copy(anime4kSkipReason = null) }
        val preset = _state.value.anime4kPreset
        if (preset == Anime4kPreset.OFF) {
            controller.setShaders(emptyList())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val paths = runCatching { AppContainer.shaderStore.pathsOf(preset) }.getOrDefault(emptyList())
            controller.setShaders(paths)
            Diag.log("anime4k: 加载 ${preset.name} codec=$codec depth=${depth}bit ${w}x$h")
        }
    }

    /**
     * 10bit 专用：等 `hwdec-current` 有值再决定挂不挂（2026-12-08）。
     *
     * `hwdec-current` 要等解码器真正 init 完才有值，所以用短轮询而不是 `delay(固定)`。
     * 超时（8 秒）按软解处理——宁可这一部没滤镜，也不赌一次冻屏。
     */
    private fun awaitHwdecThenApply(codec: String?, depth: Int, w: Int, h: Int) {
        viewModelScope.launch(Dispatchers.Default) {
            val deadline = SystemClock.elapsedRealtime() + 8_000
            while (isActive && SystemClock.elapsedRealtime() < deadline) {
                val hw = controller.currentHwdec()
                if (hw.isNotBlank()) {
                    if (hw == "no") {
                        skipAnime4k("软解 10bit 片源不适用", codec, depth, w, h)
                    } else {
                        Diag.log("anime4k: 10bit 但硬解生效（$hw），继续挂链")
                        loadAnime4kChain(codec, depth, w, h)
                    }
                    return@launch
                }
                delay(100)
            }
            skipAnime4k("软解 10bit 片源不适用", codec, depth, w, h)
        }
    }

    /**
     * 信息浮窗里点「切换解码」：按**当前实际档位**往下降一级，到底后再回到最上面（2026-12-02）。
     *
     *     硬解码+（direct） → 硬解码（copy） → 软解码（cpu） → 硬解码+ …
     *
     * 起点取 `hwdec-current` 而不是"上次设了什么"：自动链的配置永远是最初那条链，
     * 但实际可能已经退到 copy 了，按设定值降级会原地不动、看起来像没反应。
     *
     * 转回最上面时设回自动链而不是写死 `mediacodec`——个别片源固定 direct 会失败，
     * 自动链能自己退到 copy，比"点了却播不出画面"稳。用户侧不区分自动/手动，只看到三档循环。
     */
    fun cycleHwdec() {
        if (lastUrl == null) return
        val next = when (controller.currentHwdec()) {
            "mediacodec" -> HwdecMode.COPY
            "mediacodec-copy" -> HwdecMode.SOFT
            "no" -> HwdecMode.AUTO
            // 解码器重建中读不到实际值：按上次设定继续降，避免连点时原地打转
            else -> when (_state.value.hwdecMode) {
                HwdecMode.AUTO -> HwdecMode.COPY
                HwdecMode.COPY -> HwdecMode.SOFT
                HwdecMode.SOFT -> HwdecMode.AUTO
            }
        }
        controller.setHwdec(next.value)
        _state.update { it.copy(hwdecMode = next) }
    }

    init {
        controller.startPolling(viewModelScope)
        // Anime4K 的开关与预设来自启动快照（`vo`/`hwdec` 只在 MPVLib.init 前生效，
        // 进播放页这一刻就定死了，运行期再读设置也不会改变后端）
        _state.update {
            it.copy(
                anime4kEnabled = AppContainer.anime4kEnabled,
                anime4kPreset = AppContainer.anime4kPreset,
            )
        }
        viewModelScope.launch {
            controller.position.collect { v -> _state.update { it.copy(position = v) } }
        }
        viewModelScope.launch {
            controller.duration.collect { v -> _state.update { it.copy(duration = v) } }
        }
        viewModelScope.launch {
            controller.paused.collect { v ->
                _state.update { it.copy(paused = v) }
                // 暂停期间缓存不消耗 → mpv 完全不读 → 连接空闲，超过服务端容忍时长必被关（实测 70s）。
                // 记下起点，恢复播放时据此决定要不要直接重开连接（见 togglePlay）。
                pauseStartedAt = if (v) android.os.SystemClock.elapsedRealtime() else 0L
            }
        }
        viewModelScope.launch {
            controller.ended.collect { v ->
                _state.update { it.copy(ended = v) }
                if (v) {
                    onEnded()
                } else {
                    cancelAutoNext()
                }
            }
        }
        viewModelScope.launch {
            controller.tracks.collect { v -> _state.update { it.copy(tracks = v) } }
        }
        viewModelScope.launch {
            prefs = danmuRepo.prefs().let { p ->
                // 老版本把默认字号存成 72 了，这里一次性迁回 48（用户之后自己调的值不受影响）
                if (p.prefsVersion < 1) p.copy(prefsVersion = 1, fontSize = 48).also { danmuRepo.setPrefs(it) } else p
            }
            _state.update {
                it.copy(
                    danmuEnabled = prefs.enabled,
                    danmuFontSize = prefs.fontSize,
                    danmuOpacity = prefs.opacity,
                    danmuTop = prefs.topEnabled,
                    danmuBottom = prefs.bottomEnabled,
                    danmuArea = prefs.areaRatio,
                    danmuDensity = prefs.density,
                )
            }
            loadSubPrefs()
            // E1 播放偏好：默认倍速作起播初值，自动连播开关决定播完是否倒计时
            val play = runCatching { settings.playPrefs() }.getOrDefault(PlayPrefs())
            _state.update { it.copy(speed = play.defaultSpeed, autoNextEnabled = play.autoNext) }
            prepare()
        }
    }

    /** 字幕字号/位置是全局偏好，起播前读一次即可（改的时候即时推给 mpv） */
    private suspend fun loadSubPrefs() {
        val p = runCatching { settings.subPrefs() }.getOrDefault(SubPrefs())
        _state.update { it.copy(subScale = p.fontScale, subPos = p.pos) }
    }

    /**
     * 起播 / 换集共用的一套流程（DEVELOPMENT.md §4）：
     * play/info → stream → 直链起播 → 上报定时器 → 拉本季选集 → 弹幕匹配。
     * 换集时上次的弹幕轨会被 loadfile replace 一并清掉，这里只把状态复位。
     */
    private fun prepare() {
        prepareJob?.cancel()
        reportJob?.cancel()
        subtitleJob?.cancel()
        // 换集必须把片尾倒计时一起停掉（2026-11-17）：倒计时期间用户手动点「下一集」时，
        // 旧 job 还在 delay 里跑，5 秒后照样调 next() —— 那时 currentIndex 已经换成新集，
        // 会再往下跳一集。UI 上 autoNextIn 已经被下面的 copy 清成 0，看不出它还在后台跑。
        autoNextJob?.cancel()
        autoNextJob = null
        stallRecoveries = 0
        lastRecoverAt = 0L
        stalled = false
        _state.update {
            it.copy(
                loading = true,
                error = null,
                position = 0f,
                duration = 0f,
                ended = false,
                danmuEpisodeId = 0,
                danmuStatus = "",
                danmuMatched = false,
                danmuPlan = emptyList(),
                autoNextIn = 0,
                subtitleNote = "",
                resumeFrom = 0f,
            )
        }
        prepareJob = viewModelScope.launch {
            try {
                val guid = itemGuid
                val info = repo.playInfo(guid)
                playInfo = info
                // 取流拿轨道信息与真实文件名（弹幕自动匹配要用 file_stream.file_name）
                val streamResult = runCatching { repo.stream(info.media_guid) }
                val stream = streamResult.getOrNull()
                val url = repo.mediaUrl(info.media_guid)
                    ?: throw IllegalStateException("没有可用的播放地址")
                val headers = repo.mediaHeaders(url)
                lastUrl = url
                lastHeaders = headers
                lastSubs = stream?.subtitle_streams.orEmpty()
                // Anime4K 链要比 play 早/晚都行（`glsl-shaders` 是运行时属性），但必须先拿到
                // `video_stream` 判 Hi10P / 4K，否则这条链会挂在根本不该挂的片源上
                pendingChainForHwCheck = false
                applyAnime4kChain(stream)
                controller.play(url, headers, info.ts)
                // 10bit 片源：起播后确认 hwdec-current 是硬解才挂链（软解 10bit 会冻屏）
                if (pendingChainForHwCheck) {
                    val vs = stream?.video_stream
                    awaitHwdecThenApply(vs?.codec_name, vs?.bit_depth ?: 0, vs?.width ?: 0, vs?.height ?: 0)
                }
                controller.setSpeed(_state.value.speed)
                applySubtitleStyle()
                // 续播提示（2026-11-09）：每次起播都按**这一集自己**的断点判断，页内换集/下一集
                // 只要服务端推了进度也照样提示（2026-11-09 用户明确要求）。
                // 门槛与 MpvController.play() 里 pendingSeek 的判定一致（>1s 才算真断点），
                // 不一致的话会出现「提示卡说从 0.4s 继续」但这种断点其实根本没 seek。
                val resumeFrom = if (info.ts > RESUME_MIN_SEC) info.ts.toFloat() else 0f
                _state.update {
                    it.copy(
                        loading = false,
                        duration = info.duration.toFloat(),
                        title = titleOf(info),
                        seriesTitle = info.item.tv_title.ifBlank { if (info.item.episode_number > 0) info.item.title else "" },
                        resumeFrom = resumeFrom,
                    )
                }
                loadEpisodes(info, guid)
                startReporting()
                loadExternalSubtitles(guid, stream?.subtitle_streams.orEmpty())
                lastFileName = stream?.file_stream?.file_name.orEmpty()
                lastFileSize = stream?.file_stream?.size ?: 0L
                loadDanmu(guid, info)
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "起播失败") }
            }
        }
    }

    /** 选集浮窗点某一集 */
    fun playEpisode(guid: String) {
        if (guid == itemGuid) return
        viewModelScope.launch {
            // 换集前先把上一集的进度补报掉，否则服务端停在 15s 前的位置
            reportNow()
            // 再判断要不要把上一集标成已看（2026-11-29，对齐官方客户端）：
            // 必须在 itemGuid 换掉之前调，否则标的是新那一集
            markWatchedIfNearlyDone(itemGuid)
            itemGuid = guid
            prepare()
        }
    }

    /** 底部「下一集」：没有下一集时 UI 会禁用，这里也再挡一次 */
    fun next() {
        val s = _state.value
        val nextItem = s.episodes.getOrNull(s.currentIndex + 1) ?: return
        playEpisode(nextItem.guid)
    }

    // ---------- C6 自动连播 ----------

    /** 播完一集：停在最后一帧（mpv keep-open），并起倒计时 */
    private fun onEnded() {
        val s = _state.value
        // 假 EOF（2026-11-24 用户实测）：视频没放完就 EOF。
        // 根因：mpv 的 `eof-reached` = video/audio 都 `STATUS_EOF`，跟 position/duration 无关。
        // 我们的缓存策略是"补满 2 分钟就停读 60 秒"（`demuxer-hysteresis-secs=60`），
        // 这 60 秒里 HTTP 连接上没有任何数据流动，超过 nginx `send_timeout`（默认 60s）
        // 或中间的 NAT 会话时间就被对端回收；再次读时 ffmpeg 拿到断流，demux 认为文件结束。
        // 判据：位置离片尾还远 → 不是真播完，走 [recoverFromStall] 重开连接。
        if (s.duration > 0f && s.position < s.duration - EOF_TOLERANCE_SEC) {
            recoverFromStall(s.position)
            return
        }
        // eof 时 mpv 的 pause 仍是 false，界面会显示成"暂停"图标；这里统一置成暂停态
        controller.setPaused(true)
        // 播完了：把这一集标成已看（2026-11-29 对齐官方客户端）。
        // 先停掉 15s 一次的上报循环——标记会把 ts 清零，循环再上报一次又写回接近片尾的进度，
        // 服务端就会出现"已看但还有进度"这种官方客户端从不产生的组合。
        reportJob?.cancel()
        markWatchedIfNearlyDone(itemGuid)
        startAutoNext()
    }

    /**
     * 断流恢复（2026-11-26 重写）。
     *
     * **为什么不能用 seek**：目标位置落在 demux 缓存内时，mpv 走 `execute_cache_seek()`，
     * 只把 reader 指针挪回去、**不重开 HTTP 连接**——而死掉的正是那条连接。于是变成
     * 「seek 回去 → 播完缓存里剩的几秒 → 又 EOF」，两次之后停在暂停，用户点播放也起不来
     * （mpv 还在 EOF 状态，`pause=false` 不产生新数据）。19 分钟处正好撞上服务端回收连接，
     * 就是用户 2026-11-26 报的"播放中自动暂停、点了还是暂停"。
     *
     * 现在改成重新 `loadfile` 同一个直链：只有它会让 mpv 重建 demuxer 与 stream，
     * 重新发 Range 请求。代价是解码器重启、画面黑一下（几百毫秒），外挂字幕要重新挂。
     */
    private fun recoverFromStall(position: Float) {
        val now = android.os.SystemClock.elapsedRealtime()
        // 间隔够久 = 上一次恢复是真的救回来了；紧挨着再 EOF = 上次没生效，继续累加
        stallRecoveries = if (now - lastRecoverAt < RECOVER_RESET_MS) stallRecoveries + 1 else 1
        lastRecoverAt = now

        val url = lastUrl
        if (url == null || stallRecoveries > MAX_STALL_RECOVERIES) {
            stalled = true
            controller.setPaused(true)
            _state.update { it.copy(error = "网络中断，播放已停止。点画面或拖动进度条可再试，返回重进也可以") }
            return
        }
        stalled = false
        reopenAt(position)
    }

    /**
     * 从 [position] 处重开一次连接（`loadfile` 同一 URL）。
     *
     * 两个调用点共用：断流后的恢复、以及暂停太久后主动重连（见 [togglePlay]）。
     */
    private fun reopenAt(position: Float) {
        val url = lastUrl ?: return
        _state.update { it.copy(ended = false) }
        controller.reload(url, lastHeaders, position.toDouble())
        controller.setSpeed(_state.value.speed)
        // 字幕字号/位置/时间偏移都是 mpv 的全局属性，loadfile 不会重置，这里不用重新套
        // loadfile replace 会清掉外挂字幕轨，重新挂一遍（内部会再按简体优先选一次轨）
        if (lastSubs.isNotEmpty()) loadExternalSubtitles(itemGuid, lastSubs)
    }

    /** 有下一集才倒计时；电影 / 最后一集 / 关掉自动连播时什么都不做 */
    private fun startAutoNext() {
        autoNextJob?.cancel()
        if (!_state.value.autoNextEnabled) return
        if (!_state.value.hasNext) return
        autoNextJob = viewModelScope.launch {
            for (sec in AUTO_NEXT_SECONDS downTo 1) {
                _state.update { it.copy(autoNextIn = sec) }
                delay(1_000)
            }
            _state.update { it.copy(autoNextIn = 0) }
            next()
        }
    }

    /** 倒计时取消：只停倒计时，画面停在片尾不动 */
    fun cancelAutoNext() {
        autoNextJob?.cancel()
        autoNextJob = null
        _state.update { it.copy(autoNextIn = 0) }
    }

    /** play/info.parent_guid 实测是**季** guid，用它调 episode/list 拿回本季全部集（2026-11-01 探针验证） */
    private fun loadEpisodes(info: PlayInfo, guid: String) {
        if (info.parent_guid.isBlank()) {
            _state.update { it.copy(episodes = emptyList(), currentIndex = -1, seasonGuid = "") }
            return
        }
        viewModelScope.launch {
            val list = runCatching { repo.episodes(info.parent_guid) }
                .getOrDefault(emptyList())
                .sortedBy { it.episode_number }
            val index = list.indexOfFirst { it.guid == guid }
            _state.update {
                it.copy(episodes = list, currentIndex = index, seasonGuid = info.parent_guid)
            }
        }
    }

    /**
     * 静默重拉本季集列表（2026-12-01）：选集浮窗**每次打开**时调一次。
     *
     * 为什么不在本地维护状态：`episodes` 是进播放页那一刻的快照，连播几集后"上一集"的
     * `ts` / `watched` 都已经过期，浮窗会把它显示成「未观看」。本项目只在内网用，
     * 一次 `episode/list` 几十毫秒，重拉比在本地猜状态可靠得多，也不用维护三处写入点。
     *
     * 三个约束：
     * - **不清空、不动 loading**：清空会让浮窗先闪一下空白再回来
     * - **按 guid 重算 currentIndex**：请求期间可能已经换集（自动连播），直接用旧下标会错位
     * - **失败就保持原样**：打开浮窗顺手刷新失败，不该把已有列表弄没
     */
    fun refreshEpisodes() {
        val season = _state.value.seasonGuid
        if (season.isBlank()) return
        viewModelScope.launch {
            val list = runCatching { repo.episodes(season) }
                .getOrNull()
                ?.sortedBy { it.episode_number }
                ?.takeIf { it.isNotEmpty() }
                ?: return@launch
            _state.update { st ->
                val playingGuid = st.episodes.getOrNull(st.currentIndex)?.guid
                val found = if (playingGuid != null) list.indexOfFirst { it.guid == playingGuid } else -1
                st.copy(episodes = list, currentIndex = if (found >= 0) found else st.currentIndex)
            }
        }
    }

    /**
     * 外挂字幕（2026-11-02）：`stream.subtitle_streams[]` 里 `is_external == 1` 的就是外挂字幕，
     * 用 `GET /subtitle/dl/{guid}` 下到 cacheDir，再交给 mpv `sub-add`。
     *
     * 为什么不让 mpv 自己拉 URL：Authx 是「一次请求一个签名」（sign 里含 path），mpv 手里那份
     * 是给 `media/range` 签的，拿去请求 `subtitle/dl` 必然校验失败（2026-11-02 实测确认）。
     *
     * 挂上之后它就跟内嵌字幕一样是普通字幕轨：面板里按 `sid` 切换，
     * `sub-add` 时给的 title 就是面板里显示的名字（服务端给的 title 只有 jpsc/jptc 这种短码）。
     */
    private fun loadExternalSubtitles(forGuid: String, subs: List<SubtitleStream>) {
        val externals = subs.filter { it.is_external == 1 && it.guid.isNotBlank() }
        if (externals.isNotEmpty()) _state.update { it.copy(subtitleNote = "外挂字幕载入中…") }
        subtitleJob = viewModelScope.launch {
            // 先等 mpv 出时长（= 文件已 loaded、track-list 就绪），再按「简体优先」选一次内嵌轨。
            // 外挂字幕还要下载，不能让用户先对着日文默认轨看几秒（2026-11-11）。
            withContext(Dispatchers.IO) {
                // sub-add 必须晚于 loadfile：replace 会把先挂上的字幕轨一起清掉（2026-11-02）
                withTimeoutOrNull(SUBTITLE_LOAD_TIMEOUT_MS) {
                    while (controller.duration.value <= 0f) delay(100)
                }
                delay(AUTO_SUB_GRACE_MS)
            }
            if (forGuid != itemGuid) return@launch
            controller.selectPreferredSubtitle()
            if (externals.isEmpty()) return@launch

            val loaded = withContext(Dispatchers.IO) {
                val root = File(appContext.cacheDir, EXT_SUB_DIR)
                val dir = File(root, forGuid)
                runCatching { dir.mkdirs() }
                // 只留当前这集：每条字幕几十 KB，换集不清会一直堆
                runCatching { root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() } }

                var count = 0
                for ((index, sub) in externals.withIndex()) {
                    if (forGuid != itemGuid) return@withContext 0   // 已经换集，整批作废
                    val bytes = runCatching { repo.subtitleBytes(sub.guid) }.getOrNull()
                    if (bytes == null || bytes.isEmpty()) continue
                    val file = File(dir, "${index}_${safeFileName(sub.title)}.${subExt(sub.codec_name)}")
                    if (runCatching { file.writeBytes(bytes) }.isFailure) continue
                    // 一律 `auto`：选哪条交给下面的 selectPreferredSubtitle 统一决定。
                    // 原实现把「第一条挂上的外挂」强制选中，会盖掉内嵌的简体轨（2026-11-11 改）
                    controller.addSubtitle(file.absolutePath, subtitleLabel(sub), select = false)
                    count++
                }
                count
            }
            if (forGuid != itemGuid) return@launch
            // 新挂上的轨要一拍才进 track-list，等它注册完再评估一次：
            // 外挂若是 jpsc / 简日，会顶掉内嵌的日文轨
            delay(AUTO_SUB_GRACE_MS)
            controller.selectPreferredSubtitle()
            _state.update {
                it.copy(
                    subtitleNote = when {
                        loaded == 0 -> "外挂字幕下载失败"
                        loaded < externals.size -> "外挂字幕 $loaded/${externals.size} 条（部分失败）"
                        else -> "外挂字幕 $loaded 条"
                    }
                )
            }
        }
    }

    /** 面板里显示的名字：`外挂 · jpsc · jptc`（title 与 language 相同就只留一个） */
    private fun subtitleLabel(s: SubtitleStream): String {
        var title = s.title.trim().ifBlank { "外挂字幕" }
        for (ext in listOf(".srt", ".ass", ".ssa", ".vtt")) {
            if (title.endsWith(ext, ignoreCase = true)) {
                title = title.dropLast(ext.length)
                break
            }
        }
        val lang = s.language.trim()
        return if (lang.isNotEmpty() && !title.contains(lang)) "外挂 · $title · $lang" else "外挂 · $title"
    }

    /** 缓存文件扩展名：mpv 会按内容嗅探，这里只是给个正确的提示 */
    private fun subExt(codec: String): String = when (codec.lowercase()) {
        "ass", "ssa" -> "ass"
        "webvtt", "vtt" -> "vtt"
        else -> "srt"
    }

    private fun safeFileName(title: String): String =
        title.filterNot { it in "/\\:*?\"<>|" }.take(24).ifBlank { "sub" }

    /**
     * 顶部标题：`番剧名 · 第 N 集 · 单集标题`，电影只有片名。
     *
     * ⚠️ 第 3 项必须和**第 1 项实际取到的值**比，不能和 `tv_title` 比（2026-11-19 修）：
     * 电影、以及不少剧集的 `tv_title` 是空串（实测 `play/info` 里「焚城」是 title='焚城' / tv_title='' / episode=0），
     * 第 1 项会 fallback 成 `title`，而 `title != ""` 恒成立，于是拼出「焚城 · 焚城」。
     */
    private fun titleOf(info: PlayInfo): String {
        val brief = info.item
        val main = brief.tv_title.ifBlank { brief.title }
        return listOfNotNull(
            main.takeIf { it.isNotBlank() },
            brief.episode_number.takeIf { it > 0 }?.let { "第 $it 集" },
            brief.title.takeIf { it.isNotBlank() && it != main },
        ).joinToString(" · ")
    }

    fun togglePlay() {
        // 网络中断停住后，点画面等于「再试一次」：普通 togglePause 在 EOF 态下毫无作用，
        // 用户看到的就是"点了播放又变回暂停"（2026-11-26 用户报）。
        if (stalled) {
            stallRecoveries = 0
            recoverFromStall(_state.value.position)
            return
        }
        val s = _state.value
        // 暂停太久后恢复：那条连接早就被服务端关掉了（实测停读 70s 就 EOF），
        // 直接播只会先放完缓存里的几分钟、到断点再黑一次。这里干脆先重开连接再播，
        // 用户只黑一次，之后是连续的。
        // 注意排除 ended：片尾停在最后一帧时 pause 也是 true，那时点播放是要"从头重播"，
        // 走下面的 ended 分支，不能被这里改成 reload 到片尾。
        val pausedLong = !s.ended && s.paused && pauseStartedAt > 0 &&
            android.os.SystemClock.elapsedRealtime() - pauseStartedAt > PAUSE_RELOAD_MS
        if (pausedLong && lastUrl != null) {
            pauseStartedAt = 0L
            reopenAt(s.position)
            return
        }
        controller.togglePause()
        if (s.ended) {
            controller.seekTo(0.0)
            controller.setPaused(false)
        }
    }

    fun seekTo(sec: Float) {
        // 手动拖进度条 = 用户自己重开连接（seek 走 demuxer 层），顺手清掉"网络中断"提示与停住标记
        if (_state.value.error != null) _state.update { it.copy(error = null) }
        stalled = false
        controller.seekTo(sec.toDouble())
    }

    /** 续播提示卡到点自动收（3s 计时在 UI 侧，见 PlayerScreen） */
    fun dismissResumeHint() {
        if (_state.value.resumeFrom <= 0f) return
        _state.update { it.copy(resumeFrom = 0f) }
    }

    /**
     * 续播提示卡点「从头开始」：回到 0 秒。
     * `seekTo` 会顺手把 pendingSeek 清掉（MpvController 里），所以不会下一秒又被拉回断点。
     */
    fun restartFromStart() {
        controller.seekTo(0.0)
        _state.update { it.copy(resumeFrom = 0f) }
    }

    fun setSpeed(speed: Float) {
        controller.setSpeed(speed)
        _state.update { it.copy(speed = speed) }
    }

    /**
     * 把字号/位置/偏移推给 mpv。
     * mpv 的这几项是运行时属性，跨 loadfile 保留；但**偏移按单集存**，所以每集起播都要重设一次，
     * 否则切到下一集会沿用上一集的偏移。
     */
    private suspend fun applySubtitleStyle() {
        val s = _state.value
        controller.setSubScale(s.subScale)
        controller.setSubPos(s.subPos)
        val delay = runCatching { withContext(Dispatchers.IO) { subtitleStore.delay(itemGuid) } }
            .getOrDefault(0.0)
        controller.setSubDelay(delay)
        _state.update { it.copy(subDelay = delay.toFloat()) }
    }

    /** 字号倍率 ±（0.5–2.0）。SRT 与 ASS 都生效：ASS 只能整体缩放，样式/定位保持脚本原样 */
    fun adjustSubScale(delta: Float) {
        val v = ((_state.value.subScale + delta).coerceIn(SUB_SCALE_MIN, SUB_SCALE_MAX) * 10f).roundToInt() / 10f
        controller.setSubScale(v)
        _state.update { it.copy(subScale = v) }
        saveSubPrefs()
    }

    /** 纵向位置 ±（80–120，100 = 原位置）。只对纯文本字幕有效，ASS 由脚本定位 */
    fun adjustSubPos(delta: Float) {
        val v = (_state.value.subPos + delta).coerceIn(SUB_POS_MIN, SUB_POS_MAX)
        controller.setSubPos(v)
        _state.update { it.copy(subPos = v) }
        saveSubPrefs()
    }

    /** 本集字幕偏移 ±（正数 = 字幕延后） */
    fun adjustSubDelay(delta: Float) = setSubDelay(_state.value.subDelay + delta)

    fun resetSubDelay() = setSubDelay(0f)

    private fun setSubDelay(value: Float) {
        val v = value.coerceIn(SUB_DELAY_MIN, SUB_DELAY_MAX)
        controller.setSubDelay(v.toDouble())
        _state.update { it.copy(subDelay = v) }
        val guid = itemGuid
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { subtitleStore.putDelay(guid, v.toDouble()) } }
        }
    }

    private fun saveSubPrefs() {
        val p = SubPrefs(_state.value.subScale, _state.value.subPos)
        viewModelScope.launch { runCatching { settings.setSubPrefs(p) } }
    }

    fun selectAudio(id: Int) = controller.selectAudio(id)

    fun selectSubtitle(id: Int) = controller.selectSubtitle(id)

    /** 首次 10s，之后每 15s（docs/fnos-protocol.md §5 ④） */
    private fun startReporting() {
        reportJob?.cancel()
        reportJob = viewModelScope.launch {
            delay(10_000)
            while (isActive) {
                reportNow()
                delay(15_000)
            }
        }
    }


    /**
     * 弹幕主流程（DEV §4）：自动匹配 → 拉弹幕 → 转 ASS → 挂第二字幕轨。
     * 候选顺序按实测（docs/danmu-api.md §2）：拼接名 → 真实文件名 → 标题。
     * 任何一步失败都只更新面板里的说明，不阻塞播放（D7）。
     */
    private fun loadDanmu(guid: String, info: PlayInfo) {
        danmuJob?.cancel()
        danmuJob = viewModelScope.launch {
            // 全局关掉时起播不拉取；但用户在**本次播放**里手动打开过显示开关（danmuEnabled=true），
            // 就照拉照显示，只是不写回全局（2026-11-11 用户要求）
            if (!prefs.enabled && !_state.value.danmuEnabled) {
                _state.update { it.copy(danmuEnabled = false, danmuStatus = "弹幕已在设置中关闭") }
                return@launch
            }
            _state.update { it.copy(danmuLoading = true, danmuStatus = "匹配中…", danmuMatched = false) }
            val brief = info.item
            val episode = brief.episode_number
            curSeasonNumber = brief.season_number
            curEpisodeNumber = episode
            val matchTitle = brief.tv_title.ifBlank { brief.title }
            val candidates = buildList {
                if (brief.tv_title.isNotBlank() && episode > 0) {
                    add("拼接名" to "%s S%02dE%02d".format(brief.tv_title, brief.season_number, episode))
                }
                if (lastFileName.isNotBlank()) add("真实文件名" to lastFileName)
                if (matchTitle.isNotBlank()) add("标题" to matchTitle)
            }

            val season = info.parent_guid.ifBlank { guid }
            val outcome = runCatching {
                // tvTitle/season_number 给"原生匹配"用（danmu_api 没配时靠它搜弹弹play）
                danmuRepo.resolve(
                    fnosKey = guid,
                    seasonKey = season,
                    episodeNumber = episode,
                    candidates = candidates,
                    tvTitle = matchTitle,
                    seasonNumber = brief.season_number,
                    localEpisodeCount = _state.value.episodes.size,
                )
            }.getOrElse { e ->
                _state.update { it.copy(danmuLoading = false, danmuStatus = "匹配异常：${e.message}") }
                return@launch
            }
            val mapping = outcome.mapping
            if (mapping == null) {
                danmuItems = emptyList()
                _state.update {
                    it.copy(
                        danmuLoading = false,
                        danmuMatched = false,
                        // 关键：把上一集的计划清掉，否则换集后会继续飘上一集的弹幕
                        danmuPlan = emptyList(),
                        danmuStatus = if (outcome.noSource) {
                            "弹幕源都关了（设置 → 弹幕来源）"
                        } else {
                            "未匹配到弹幕，可手动搜索"
                        },
                    )
                }
                return@launch
            }
            // 换集后旧集的匹配可能才回来，别把上一集的弹幕挂到这一集上
            if (guid != itemGuid) return@launch

            baseShift = mapping.shiftSec
            // 本地映射表走 IO（首次访问要读文件，见 DanmuStore 的内存镜像说明）
            shiftOverride = withContext(Dispatchers.IO) { danmuRepo.shiftOverride(guid) }
            _state.update { it.copy(danmuEpisodeId = mapping.episodeId, danmuMatched = true) }

            danmuItems = runCatching { danmuRepo.comments(mapping.episodeId) }.getOrDefault(emptyList())
            if (danmuItems.isEmpty()) {
                _state.update {
                    it.copy(danmuLoading = false, danmuStatus = "弹幕为空或拉取失败（可重试）")
                }
                return@launch
            }
            replan(mapping, outcome, forGuid = guid)
        }
    }

    /**
     * 用当前 items + 样式 + 校准重算一遍弹幕计划（改样式、改校准都走这里）。
     * 纯 CPU 计算，不落文件、不碰 mpv，比 ASS 时代省掉"写文件 + sub-add + 换轨"三步。
     */
    private suspend fun replan(
        mapping: DanmuMapping,
        outcome: DanmuRepo.ResolveOutcome? = null,
        forGuid: String = itemGuid,
    ) {
        val shift = baseShift + shiftOverride
        val result = withContext(Dispatchers.Default) {
            DanmakuPlanner.plan(
                items = danmuItems,
                fontSize = prefs.fontSize,
                areaRatio = prefs.areaRatio,
                density = prefs.density,
                shiftSec = shift,
                showTop = prefs.topEnabled,
                showBottom = prefs.bottomEnabled,
                // 真实字体度量：宽度直接决定入轨判定和滚动速度，不要用估算（见 measurePaint）
                measure = ::measureDanmakuText,
            )
        }
        // 计算期间用户可能已经换集，这一份结果就作废（纯 CPU 计算不响应 cancel，只能在这里挡）
        if (forGuid != itemGuid) return
        val from = when {
            mapping.matchedBy == "手动" -> "手动匹配"
            mapping.matchedBy == "手动·季映射" -> "手动匹配（本季）"
            outcome?.fromCache == true -> "缓存映射"
            else -> mapping.matchedBy
        }
        _state.update {
            it.copy(
                danmuLoading = false,
                danmuMatched = true,
                danmuPlan = result.entries,
                danmuShift = shift.toFloat(),
                danmuStatus = matchInfoText(mapping, from, result.emitted),
            )
        }
    }

    /**
     * 弹幕面板里那段说明（2026-11-05 用户要求改版）：
     *
     * ```
     * 第1季 第3集 · 剧名搜索
     * 冰菓 / 第3话 手作事件
     * 显示 2381 条
     * ```
     *
     * 第一行是飞牛刮削的季/集（+ 命中来源），第二行是**弹弹play 返回的剧名与集名**，
     * 第三行是**实际渲染出来的条数**（拉取条数 − 轨道排不下被丢弃的）。
     * 不显示丢弃数和规划耗时：那些是性能指标，排查"挂错番/挂错集"时没用。
     */
    private fun matchInfoText(mapping: DanmuMapping, from: String, shown: Int): String {
        val seasonEp = buildString {
            if (curSeasonNumber > 0) append("第${curSeasonNumber}季 ")
            if (curEpisodeNumber > 0) append("第${curEpisodeNumber}集")
            if (isNotEmpty() && from.isNotBlank()) append(" · $from")
        }.ifBlank { from }
        val titles = listOf(mapping.animeTitle, mapping.episodeTitle)
            .filter { it.isNotBlank() }
            .joinToString(" / ")
        val count = if (shown > 0) "显示 $shown 条" else ""
        return listOf(seasonEp, titles, count).filter { it.isNotBlank() }.joinToString("\n")
    }

    // ---------- 播放页弹幕面板的动作（D6 / D7 / 设置） ----------

    fun retryDanmu() {
        val info = playInfo ?: return
        loadDanmu(itemGuid, info)
    }

    /**
     * 弹幕显示开关（2026-11-11 改）：**只管本次播放**——只改 UI 状态，不写全局偏好。
     *
     * - 不动 `danmuStatus`：反复拨动不会把匹配结果的说明文字冲掉（原来会变成"本次播放已隐藏弹幕"）
     * - 全局关着也能打开：打开后按本次会话拉取并展示（[loadDanmu] 的守卫认这个开关），
     *   但**不写回** DataStore，退出播放页重进仍按设置页的全局开关
     */
    fun setDanmuEnabled(enabled: Boolean) {
        _state.update { it.copy(danmuEnabled = enabled) }
        if (enabled && _state.value.danmuPlan.isEmpty()) retryDanmu()
    }

    /** ±0.5s 校准：写回本集，并重算一次计划（几十 ms） */
    fun adjustShift(delta: Float) {
        shiftOverride += delta.toDouble()
        val guid = itemGuid
        viewModelScope.launch {
            val mapping = withContext(Dispatchers.IO) {
                danmuRepo.putShiftOverride(guid, shiftOverride)
                danmuRepo.mapping(guid)
            }
            if (mapping != null) replan(mapping, forGuid = guid)
        }
    }

    fun resetShift() {
        if (shiftOverride == 0.0) return
        shiftOverride = 0.0
        val guid = itemGuid
        viewModelScope.launch {
            val mapping = withContext(Dispatchers.IO) {
                danmuRepo.putShiftOverride(guid, 0.0)
                danmuRepo.mapping(guid)
            }
            if (mapping != null) replan(mapping, forGuid = guid)
        }
    }

    /** 样式改动：存偏好 + 重转换轨 */
    fun updateStyle(fontSize: Int = prefs.fontSize,
                    opacity: Float = prefs.opacity,
                    area: Float = prefs.areaRatio,
                    density: Int = prefs.density,
                    top: Boolean = prefs.topEnabled,
                    bottom: Boolean = prefs.bottomEnabled) {
        prefs = prefs.copy(
            fontSize = fontSize,
            opacity = opacity,
            areaRatio = area,
            density = density,
            topEnabled = top,
            bottomEnabled = bottom,
        )
        _state.update {
            it.copy(
                danmuFontSize = prefs.fontSize,
                danmuOpacity = prefs.opacity,
                danmuArea = prefs.areaRatio,
                danmuDensity = prefs.density,
                danmuTop = prefs.topEnabled,
                danmuBottom = prefs.bottomEnabled,
            )
        }
        viewModelScope.launch {
            danmuRepo.setPrefs(prefs)
            val guid = itemGuid
            val mapping = withContext(Dispatchers.IO) { danmuRepo.mapping(guid) }
            if (mapping != null) replan(mapping, forGuid = guid)
        }
    }

    // ---------- 手动匹配（D3） ----------

    fun openManual() {
        _state.update {
            it.copy(manual = DanmuManualState(keyword = it.seriesTitle.ifBlank { it.title }))
        }
    }

    fun closeManual() = _state.update { it.copy(manual = null) }

    /** 从剧集列表退回搜索结果 */
    fun selectManualAnimeBack() = _state.update {
        it.copy(manual = it.manual?.copy(selected = null, episodes = emptyList()))
    }

    fun onManualKeyword(v: String) {
        _state.update { it.copy(manual = it.manual?.copy(keyword = v)) }
    }

    fun searchManual() {
        val m = _state.value.manual ?: return
        val kw = m.keyword.trim()
        if (kw.isEmpty()) {
            _state.update { it.copy(manual = m.copy(error = "请输入关键词")) }
            return
        }
        _state.update { it.copy(manual = m.copy(searching = true, error = null, selected = null, episodes = emptyList())) }
        viewModelScope.launch {
            runCatching { danmuRepo.searchAnime(kw) }
                .onSuccess { list ->
                    _state.update {
                        it.copy(manual = it.manual?.copy(searching = false, animes = list, error = if (list.isEmpty()) "没有搜到" else null))
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(manual = it.manual?.copy(searching = false, error = e.message ?: "搜索失败")) }
                }
        }
    }

    fun selectManualAnime(anime: AnimeItem) {
        _state.update { it.copy(manual = it.manual?.copy(selected = anime, loadingEpisodes = true, error = null)) }
        viewModelScope.launch {
            runCatching { danmuRepo.bangumi(anime.animeId) }
                .onSuccess { info ->
                    _state.update {
                        it.copy(manual = it.manual?.copy(loadingEpisodes = false, episodes = info.episodes))
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(manual = it.manual?.copy(loadingEpisodes = false, error = e.message ?: "拉剧集失败")) }
                }
        }
    }

    fun applyManualEpisode(episode: BangumiEpisode) {
        val manual = _state.value.manual ?: return
        val anime = manual.selected ?: return
        viewModelScope.launch {
            val info = playInfo
            val season = info?.parent_guid.orEmpty().ifBlank { itemGuid }
            // 连带把整季的剧集表存下来：同季其他集切过去时会按集号自动换 episodeId
            danmuRepo.saveManual(
                fnosKey = itemGuid,
                seasonKey = season,
                animeId = anime.animeId,
                animeTitle = anime.animeTitle,
                localEpisodeNumber = info?.item?.episode_number ?: 0,
                selected = episode,
                allEpisodes = manual.episodes,
            )
            _state.update { it.copy(manual = null) }
            val cur = info ?: return@launch
            loadDanmu(itemGuid, cur)
        }
    }

    suspend fun reportNow() {
        val info = playInfo ?: return
        val pos = controller.position.value
        if (pos <= 0f) return
        val dur = controller.duration.value.takeIf { it > 0f } ?: info.duration.toFloat()
        runCatching {
            repo.record(
                itemGuid = itemGuid,
                mediaGuid = info.media_guid,
                videoGuid = info.video_guid,
                audioGuid = info.audio_guid,
                subtitleGuid = info.subtitle_guid,
                ts = pos.toDouble(),
                duration = dur.toDouble(),
            )
        }
    }

    /**
     * 离开播放页（`PlayerActivity.onStop`）：补一次进度上报；**真的退出**（不是切后台）且
     * 已播到 [WATCHED_THRESHOLD] 以上时，再把这一集标成已看（2026-11-29 对齐官方客户端）。
     *
     * 为什么用 `exitScope`：ViewModel 随后就销毁，`viewModelScope` 会被取消，这条写入必须活着。
     * 为什么 record 和标记要放在**同一个协程里顺序执行**：标记会把 `ts` 清零，
     * 两者并发的话可能先清后写，服务端留下"已看但还有 95% 进度"的组合。
     *
     * @param finishing true = 正在退出播放页（返回/左箭头）；false = 只是切到后台
     */
    fun reportOnExit(finishing: Boolean = false) {
        reportJob?.cancel()
        val info = playInfo ?: return
        val pos = controller.position.value
        if (pos <= 0f) return
        val dur = controller.duration.value.takeIf { it > 0f } ?: info.duration.toFloat()
        val guid = itemGuid
        val markWatched = finishing && dur > 0f && pos >= dur * WATCHED_THRESHOLD
        exitScope.launch {
            runCatching {
                repo.record(
                    itemGuid = guid,
                    mediaGuid = info.media_guid,
                    videoGuid = info.video_guid,
                    audioGuid = info.audio_guid,
                    subtitleGuid = info.subtitle_guid,
                    ts = pos.toDouble(),
                    duration = dur.toDouble(),
                )
            }
            if (markWatched) runCatching { repo.setWatched(guid, true) }
            // 两笔都写完了才通知详情页重拉集列表（2026-11-29）。
            // 详情页的 ON_RESUME 比这两笔请求先到，只按生命周期刷新会拿到退出前的旧数据。
            AppContainer.playbackWrites.value += 1
        }
    }

    /**
     * 进度过 [WATCHED_THRESHOLD] 就把这一集标成已看（2026-11-29）。
     *
     * 服务端副作用：标记会把该集 `ts` 清零（`docs/fnos-protocol.md` §4 结论 2），
     * 所以只在高进度时做；取消已看不会恢复进度，这是官方客户端的既有行为。
     * 用 `exitScope` 发请求：换集/退出时 `viewModelScope` 可能已经被取消，这条写入得活着。
     *
     * @param guid 要标记的**集** guid，调用方必须在切换 `itemGuid` 之前把旧值传进来
     */
    private fun markWatchedIfNearlyDone(guid: String) {
        val info = playInfo ?: return
        val pos = controller.position.value
        val dur = controller.duration.value.takeIf { it > 0f } ?: info.duration.toFloat()
        if (dur <= 0f || pos < dur * WATCHED_THRESHOLD) return
        exitScope.launch { runCatching { repo.setWatched(guid, true) } }
    }

    companion object {
        private val exitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

        /** C6 自动连播倒计时秒数（原 5s，2026-11-02 用户觉得太久改成 3s） */
        private const val AUTO_NEXT_SECONDS = 3

        /**
         * 断点续播的门槛（秒）：与 `MpvController.play()` 里 `pendingSeek = startSec.takeIf { it > 1.0 }`
         * 保持一致——不到 1s 等于从头播，没必要弹「继续播放」。
         */
        private const val RESUME_MIN_SEC = 1.0

        /** 外挂字幕缓存目录（cacheDir 下），按单集 guid 分子目录 */
        private const val EXT_SUB_DIR = "ext_subs"

        /** 等 mpv 完成 loadfile 的上限；超时也继续挂，最坏是这条字幕不生效 */
        private const val SUBTITLE_LOAD_TIMEOUT_MS = 15_000L

        /**
         * 自动择轨前的缓冲（ms）：mpv 的 track-list 是懒注册的，`sub-add` 之后要一拍才出现新轨；
         * 起播后也要等 duration 有值再读。300ms 足够，纯本地操作（2026-11-11）。
         */
        private const val AUTO_SUB_GRACE_MS = 300L

        /** 字幕字号倍率范围（1.0 = 原样） */
        private const val SUB_SCALE_MIN = 0.5f
        private const val SUB_SCALE_MAX = 2f

        /** 字幕纵向位置范围（100 = 原位置；>100 往下，文档提示过高会被裁切） */
        private const val SUB_POS_MIN = 80f
        private const val SUB_POS_MAX = 120f

        /** 字幕时间偏移范围（秒） */
        private const val SUB_DELAY_MIN = -30f
        private const val SUB_DELAY_MAX = 30f

        /**
         * 判定"真播完"的位置容差（秒）。`eof-reached` 是解码器排空就成立，与 position 无关；
         * 断流假 EOF 时位置还差得远。5 秒足够覆盖最后一帧/duration 取整误差。
         */
        private const val EOF_TOLERANCE_SEC = 5f

        /**
         * 判定"播到 95% 以上"就自动标记已看（2026-11-29，对齐官方客户端）。
         * 只在三个时机判断：退出播放页 / 换集（下一集按钮、选集浮窗）/ 播完。
         * 取 95% 是照官方客户端的行为，留 5% 给片尾字幕，避免差几秒没看完就被标已看。
         */
        private const val WATCHED_THRESHOLD = 0.95f

        /** 断流恢复的重新 loadfile 上限：间隔 [RECOVER_RESET_MS] 内连续撞到才算数 */
        private const val MAX_STALL_RECOVERIES = 2

        /**
         * 两次断流间隔超过这个值，就认为上次恢复生效了（正常播放的断流间隔以分钟计）。
         * 反过来，紧挨着再 EOF 说明恢复没救回来，继续累加、够次数就停手。
         */
        private const val RECOVER_RESET_MS = 10_000L

        /**
         * 暂停超过这个时长，恢复播放时直接重开连接。
         * 依据是 2026-11-26 的 TCP 实测：停读 60 秒还活着、70 秒就被 nginx 关掉。
         * 取 60 秒是因为暂停那一刻起就不再补读，到第 60 秒已经在断开边缘了。
         */
        private const val PAUSE_RELOAD_MS = 60_000L
    }
}
