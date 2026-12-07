package com.wgaham.fndanmaku.di

import android.content.Context
import com.wgaham.fndanmaku.data.danmu.DanmuRepo
import com.wgaham.fndanmaku.data.danmu.Diag
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.store.CacheCleaner
import com.wgaham.fndanmaku.data.store.DanmuStore
import com.wgaham.fndanmaku.data.store.Settings
import com.wgaham.fndanmaku.data.store.SubtitleStore
import com.wgaham.fndanmaku.player.Anime4kPreset
import com.wgaham.fndanmaku.player.ShaderStore
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

/**
 * 手工单例，无 DI 框架（docs/DEVELOPMENT.md §2）。
 */
object AppContainer {

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        // 诊断日志落到 filesDir（HyperOS 上 logcat 可读窗口太小，捞不到业务日志）
        Diag.init(appContext.filesDir)
    }

    val settings: Settings by lazy { Settings(appContext) }

    /** 带 Authx 的客户端，API 与图片共用 */
    val client: OkHttpClient by lazy { FnosRepo.defaultClient() }

    val repo: FnosRepo by lazy { FnosRepo(settings, client) }

    /** 字幕进度偏移（按单集存） */
    val subtitleStore: SubtitleStore by lazy { SubtitleStore(appContext.filesDir) }

    /** 弹幕本地存储（mapping.json / cache） */
    val danmuStore: DanmuStore by lazy { DanmuStore(appContext.filesDir) }

    /** E1 缓存清理：海报磁盘缓存 + 外挂字幕临时文件 + 弹幕 JSON 缓存 */
    val cacheCleaner: CacheCleaner by lazy { CacheCleaner(appContext) }

    /**
     * 最近一次播放的条目与位置。`play/record` 是异步上报的，首页 resume 时可能查得比服务端落库早，
     * 所以「继续观看」的顺序与进度**本地兜一层**：直接把这集顶到第一位（2026-11-01 用户反馈）。
     */
    @Volatile
    var lastPlayedGuid: String = ""

    @Volatile
    var lastPlayedTs: Double = 0.0

    /**
     * 播放页把「进度 + 95% 自动标记已看」**都写完**之后自增（2026-11-29）。
     *
     * 为什么需要它：退出播放页时那两笔写入都在 `PlayerActivity.onStop` 的 IO 协程里异步发出，
     * 详情页的 `ON_RESUME` 常常比它们先到 → 只按生命周期刷新会拿到**退出前**的数据，
     * 表现为"返回后进度/已看状态不动"。订阅这个计数器就是"服务端确实写完了"的信号。
     */
    val playbackWrites = MutableStateFlow(0)

    /** 弹幕服务：独立 OkHttp（不走 Authx），鉴权只在路径 TOKEN */
    val danmuRepo: DanmuRepo by lazy { DanmuRepo(settings, danmuStore) }

    /** Anime4K 着色器落盘（assets → filesDir），见 `player/ShaderStore` */
    val shaderStore: ShaderStore by lazy { ShaderStore(appContext) }

    /**
     * Anime4K 的启动快照（2026-12-07）。
     *
     * 为什么缓存成静态字段：`vo`/`gpu-api`/`gpu-context`/`hwdec` 都必须在 `MPVLib.init`
     * 之前设好，而 `PlayerActivity.onCreate` 是同步调用 `ensureInit()`，没有机会 `await`
     * 一次 DataStore。所以由 `App` 在后台订阅设置，这里只保存最新一份。
     */
    @Volatile
    var anime4kEnabled: Boolean = false

    /** 当前预设（开关关着时也保留，进播放页直接沿用） */
    @Volatile
    var anime4kPreset: Anime4kPreset = Anime4kPreset.OFF
}
