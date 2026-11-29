package com.wgaham.fndanmaku.data.fnos

import android.util.Log
import com.wgaham.fndanmaku.data.store.ServerCfg
import com.wgaham.fndanmaku.data.store.Settings
import kotlinx.serialization.json.Json
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

class FnosException(val code: Int, override val message: String) : Exception(message)

/**
 * 飞牛影视业务封装：登录 / 浏览 / 图片地址。
 * code == -2 静默重登一次（需求 A3），其余非 0 统一当失败抛给 UI。
 */
class FnosRepo(
    private val settings: Settings,
    private val client: OkHttpClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        // 必须开：否则等于默认值的字段会被整个省略（level/header/subtitle_guid 全丢，
        // 服务端会回 "Invalid Params"）——2026-11-01 实测踩到
        encodeDefaults = true
        // null 仍然省略：play/record 的 resolution/bitrate 传 null 会被判非法
        explicitNulls = false
    }

    @Volatile
    private var api: FnosApi? = null

    @Volatile
    private var apiBase: String? = null

    /** 规范化用户输入的地址：补 scheme、补默认端口、去尾斜杠、截掉多余的 /v */
    fun normalize(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        val schemeEnd = s.indexOf("://") + 3
        val hostPart = s.substring(schemeEnd)
        // 没有显式端口就补默认端口
        val slash = hostPart.indexOf('/')
        val authority = if (slash >= 0) hostPart.substring(0, slash) else hostPart
        val rest = if (slash >= 0) hostPart.substring(slash) else ""
        val withPort = if (authority.contains(':')) authority else "$authority:${FnosConstants.DEFAULT_PORT}"
        s = s.substring(0, schemeEnd) + withPort + rest
        // 用户可能把 /v 也粘进来
        s = s.trimEnd('/')
        if (s.endsWith("/v")) s = s.removeSuffix("/v")
        return s.trimEnd('/')
    }

    private fun apiFor(base: String): FnosApi {
        api?.takeIf { apiBase == base }?.let { return it }
        val retrofit = Retrofit.Builder()
            .baseUrl("$base/v/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
        return retrofit.create(FnosApi::class.java).also {
            api = it
            apiBase = base
        }
    }

    /** 冷启动时把本地存的 token 恢复到会话里 */
    suspend fun restoreSession(): ServerCfg? {
        val cfg = settings.currentServerOnce() ?: return null
        applySession(cfg)
        return cfg
    }

    private fun applySession(cfg: ServerCfg) {
        ApiSession.token = cfg.token.takeIf { it.isNotBlank() }
        ApiSession.baseUrl = cfg.url
    }

    /**
     * 登录成功即落库（含 token）。
     *
     * ⚠️ **可被打断**：登录请求期间会先把 [ApiSession.token] 清空（登录不能带旧 token），
     * 所以无论成功、失败还是被用户按返回打断，都必须把会话恢复成进来时的样子——
     * 否则一次打断就能把正在用的服务器会话搞成"没 token"，整页请求全挂。
     * （2026-11-02 需求：登录/切服务器都要能按返回打断）
     */
    suspend fun login(urlInput: String, username: String, password: String): ServerCfg {
        val base = normalize(urlInput)
        require(base.isNotEmpty()) { "服务器地址不能为空" }
        val prevToken = ApiSession.token
        val prevBase = ApiSession.baseUrl
        val token = try {
            // 登录请求不带旧 token
            ApiSession.token = null
            apiFor(base).login(
                LoginReq(username = username, password = password, nonce = randomNonce())
            )
        } catch (e: CancellationException) {
            // 用户按返回打断：不是失败，别当错误提示
            throw e
        } catch (e: Exception) {
            throw FnosException(-1, "连接失败：${e.message ?: "网络异常"}")
        } finally {
            // 成功/失败/被打断三种情况都先还原会话，避免遗留"没 token"的半截状态；
            // 成功路径紧接着 applySession 会把它覆盖成新服务器
            ApiSession.token = prevToken
            ApiSession.baseUrl = prevBase
        }

        if (token.code != 0) throw FnosException(token.code, token.msg.ifBlank { "登录失败" })
        val t = token.data?.token.orEmpty()
        if (t.isBlank()) throw FnosException(-1, "登录失败：服务端未返回 token")

        val cfg = ServerCfg(
            id = base,
            name = base.substringAfter("://"),
            url = base,
            username = username,
            password = password,
            token = t,
        )
        // 落库（挂起）与切会话必须成对完成：若在两者之间被打断，
        // 会出现"配置已指向新服务器、会话还是旧的"这种矛盾状态。这段很短，禁掉取消即可。
        withContext(NonCancellable) {
            settings.upsert(cfg)
            applySession(cfg)
        }
        return cfg
    }

    private suspend fun relogin(): Boolean {
        val cfg = settings.currentServerOnce() ?: return false
        if (cfg.username.isBlank() || cfg.password.isBlank()) return false
        return try {
            val res = apiFor(cfg.url).login(
                LoginReq(username = cfg.username, password = cfg.password, nonce = randomNonce())
            )
            val t = res.data?.token.orEmpty()
            if (res.code != 0 || t.isBlank()) {
                false
            } else {
                settings.upsert(cfg.copy(token = t))
                ApiSession.token = t
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 统一请求包装：code==-2 静默重登一次，非 0 抛错。
     *
     * 返回 `T?`：服务端对"没有数据"的情况会返回 `code=0, data=null`（例如对单集 guid 调
     * season/list）。以前这里写 `env.data ?: Unit as T`，遇到 null 会抛
     * `kotlin.Unit cannot be cast to java.util.List`，调用方看到的就是这个报错。
     */
    private suspend fun <T : Any> exec(block: suspend (FnosApi) -> Envelope<T>): T? {
        val cfg = settings.currentServerOnce() ?: throw FnosException(-1, "未配置服务器")
        val api = apiFor(cfg.url)
        var env = block(api)
        if (env.code == -2) {
            if (!relogin()) throw FnosException(-2, "登录已过期，请重新登录")
            env = block(api)
        }
        if (env.code != 0) throw FnosException(env.code, env.msg.ifBlank { "请求失败（code=${env.code}）" })
        return env.data
    }

    suspend fun libraries(): List<MediaLibrary> = exec { it.libraries() } ?: emptyList()

    /**
     * 库/目录下的条目。
     *
     * 实测（tools/out/20261031-213837）：归属键必须是 ancestor_guid —— 传 guid 时服务端不做过滤，
     * 两个不同的库会返回完全相同的全库数据（这正是 M1 的"每个库都一样"的 bug）。
     * tags.type 只认这几个值，不加 tags 会把 Season/Episode 一起平铺出来。
     */
    suspend fun items(ancestorGuid: String, page: Int, pageSize: Int = 50): ItemListData =
        exec {
            it.items(
                ItemListReq(
                    ancestor_guid = ancestorGuid,
                    tags = Tags(type = ITEM_TYPES),
                    exclude_grouped_video = 1,
                    sort_type = "DESC",
                    sort_column = "create_time",
                    page = page,
                    page_size = pageSize,
                )
            )
        } ?: ItemListData()

    /**
     * 条目详情（`GET /item/{guid}`）。只为拿 `backdrops`（宽幅大图）——列表接口全都不返回这个字段。
     * 拿不到就当没有，详情页会回落到剧照/竖版海报，不该因为详情接口失败而整页报错。
     */
    suspend fun itemDetail(guid: String): ItemDetail =
        runCatching { exec { it.itemDetail(guid) } ?: ItemDetail() }
            // 静默回落会让人以为"接口没这个字段"，实际多半是反序列化炸了——留一行日志，
            // 排查时 `adb logcat -s FnosRepo` 就能看到（2026-11-03 就因为吞异常多绕了一圈）
            .onFailure { Log.w("FnosRepo", "itemDetail($guid) 失败，大图将回落：${it.message}") }
            .getOrDefault(ItemDetail())

    suspend fun seasons(guid: String): List<Season> = exec { it.seasons(guid) } ?: emptyList()

    suspend fun episodes(guid: String): List<PlayListItem> = exec { it.episodes(guid) } ?: emptyList()

    suspend fun continueWatching(): List<PlayListItem> = exec { it.playList() } ?: emptyList()

    /**
     * 标记 / 取消已看（2026-11-29 实证）。
     *
     * ⚠️ 传**季** guid 时服务端会级联到该季全部集，并把每集的 `ts`（播放进度）清零；
     * 取消标记只把 `watched` 置回 0，**进度不会恢复**。调用方必须先让用户确认。
     * 详见 docs/fnos-protocol.md §4 结论 2。
     */
    suspend fun setWatched(guid: String, watched: Boolean) {
        exec { api ->
            if (watched) api.markWatched(WatchedReq(guid)) else api.unmarkWatched(WatchedReq(guid))
        }
    }

    /**
     * 全局搜索（2026-11-05 实测 `/search/list?q=`）：返回体 `data` 直接是条目数组，
     * 字段与 `item/list` 相同（含 poster/tv_title/episode_number）。
     * 服务端是**模糊匹配**（搜"天才"会连"生活大爆炸"一起出来），不做本地二次过滤。
     */
    suspend fun search(keyword: String): List<PlayListItem> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        return (exec { it.search(kw) } ?: emptyList())
            .filter { it.type in ITEM_TYPES }
    }

    suspend fun playInfo(itemGuid: String): PlayInfo =
        exec { it.playInfo(PlayInfoReq(itemGuid)) }
            ?: throw FnosException(-1, "拿不到播放信息")

    suspend fun stream(mediaGuid: String): StreamInfo = exec {
        val ip = Authx.md5(ApiSession.baseUrl ?: "")
        it.stream(StreamReq(media_guid = mediaGuid, ip = ip, nonce = randomNonce()))
    } ?: StreamInfo()

    /**
     * 外挂字幕原始字节。
     *
     * ⚠️ 必须由 App 自己下载、再交给 mpv 本地文件播放，**不能把 URL 直接喂给 mpv**：
     * Authx 签名是「一次请求一个签名」（sign 里含 path），mpv 的 http-header-fields 里那份
     * 是给 `media/range` 签的，换到 `subtitle/dl` 必然校验失败（2026-11-02 实测确认）。
     */
    suspend fun subtitleBytes(guid: String): ByteArray {
        val base = ApiSession.baseUrl ?: throw FnosException(-1, "未配置服务器")
        return apiFor(base).subtitleFile(guid).bytes()
    }

    /**
     * 直链地址（唯一播放路径，docs/fnos-protocol.md §5 ③）。
     * 不带 direct_link_quality_index：画质切换已砍，局域网只放原盘（DEVELOPMENT.md §1.3）。
     */
    fun mediaUrl(mediaGuid: String): String? {
        val base = ApiSession.baseUrl ?: return null
        return "$base/v/api/v1/media/range/$mediaGuid"
    }

    /**
     * mpv 自己拉流，签名头要提前造好塞进 http-header-fields。
     * 与服务端校验用的 path/query 与真实请求一致，签名才有效。
     */
    fun mediaHeaders(url: String): String {
        val httpUrl = url.toHttpUrlOrNull() ?: return ""
        val authx = Authx.headerValue("GET", httpUrl.encodedPath, httpUrl.encodedQuery, null)
        return listOf(
            "${FnosConstants.HEADER_AUTHX}: $authx",
            "${FnosConstants.HEADER_AUTHORIZATION}: ${ApiSession.token.orEmpty()}",
            "${FnosConstants.HEADER_COOKIE}: ${FnosConstants.COOKIE_VALUE}",
            "${FnosConstants.HEADER_TRIM_CLIENT}: ${FnosConstants.TRIM_CLIENT_VALUE}",
        ).joinToString(",")
    }

    /** 进度上报：必须带 Referer */
    suspend fun record(
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        audioGuid: String,
        subtitleGuid: String,
        ts: Double,
        duration: Double,
        resolution: String? = null,
        bitrate: Int? = null,
    ) {
        val base = ApiSession.baseUrl ?: return
        val referer = "$base/v/video/$itemGuid?media_guid=$mediaGuid"
        exec {
            it.record(
                referer,
                RecordReq(
                    item_guid = itemGuid,
                    media_guid = mediaGuid,
                    video_guid = videoGuid,
                    audio_guid = audioGuid,
                    subtitle_guid = subtitleGuid,
                    ts = ts.toInt(),
                    duration = duration.toInt(),
                    resolution = resolution,
                    bitrate = bitrate,
                ),
            )
        }
    }

    suspend fun logout() {
        runCatching { exec { it.logout() } }
        val cfg = settings.currentServerOnce() ?: return
        settings.clearToken(cfg.id)
        ApiSession.token = null
    }

    /** 图片直连：{base}/v/api/v1/sys/img + poster（docs/fnos-protocol.md §6） */
    fun imageUrl(poster: String, width: Int = 400): String? {
        val base = ApiSession.baseUrl ?: return null
        if (poster.isBlank()) return null
        return "$base/v/api/v1/sys/img$poster?w=$width"
    }

    private fun randomNonce() = (Random.nextInt(900000) + 100000).toString()

    companion object {
        /** 浏览用的类型集合：加上 Season/Episode 会把整季整集平铺成列表 */
        private val ITEM_TYPES = listOf("Movie", "TV", "Directory", "Video")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(AuthxInterceptor())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
