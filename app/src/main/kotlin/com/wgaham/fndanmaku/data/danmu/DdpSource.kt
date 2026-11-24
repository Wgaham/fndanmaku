package com.wgaham.fndanmaku.data.danmu

import com.wgaham.fndanmaku.data.store.DdpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 弹弹play 原生弹幕通道（2026-11-05），只保留 **nipaplay 中转** 一条：
 * `{gateway}/api/v2/...`，Bearer token（`/api/v2/login` 换，401 重登一次）。
 *
 * 曾经的"免登录镜像"（`api.danmaku.weeblify.app`）**已删除**：国内直连 TLS 被 RST
 * （PC 实测 0.33 s `WinError 10054`）、手机上能握手但吞吐 ~40 B/s（15 s 只收 610/2494 字节），
 * 等于不可用，留着只会每集白等一次超时。协议记录仍留在 `docs/dandanplay-native.md`。
 *
 * **实测事实**（同文档）：响应顶层直接是 `animes`/`bangumi`/`comments`，外面没有 `data` 包一层；
 * `/v2/match` 走不通，所以自动匹配只能自己用「搜索 → 详情 → 按集号选」拼出来。
 *
 * 全部方法都是「失败返回空」，调用方按空继续降级，不抛异常。
 */
internal class DdpSource(
    private val account: DdpAccount,
    private val client: OkHttpClient,
    private val json: Json,
) {
    private val loginMutex = Mutex()

    /**
     * 专用 HTTP 客户端：比 danmu_api 那套（8s/15s）短。
     * 中转正常时单次请求 0.2~0.3 s，6/8/12 s 足够，异常网络也不至于把匹配拖成半分钟。
     */
    private val http: OkHttpClient = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var token: String? = null

    /** 本次进程里验证过能用的网关（主线路挂了就记住备线路，免得每次先撞一次超时） */
    @Volatile
    private var gateway: String? = null

    // ---------- 三个环节 ----------

    suspend fun searchAnime(keyword: String): List<AnimeItem> {
        if (keyword.isBlank()) return emptyList()
        val arr = (fetch("/v2/search/anime?keyword=" + enc(keyword)) ?: return emptyList())["animes"]?.asArray()
            ?: return emptyList()
        return arr.mapNotNull { it.toAnime() }
    }

    suspend fun bangumi(animeId: Int): BangumiInfo? {
        if (animeId <= 0) return null
        val obj = (fetch("/v2/bangumi/$animeId") ?: return null)["bangumi"]?.asObject() ?: return null
        return obj.toBangumi().takeIf { it.episodes.isNotEmpty() }
    }

    suspend fun comments(episodeId: Int): List<CommentDto> {
        if (episodeId <= 0) return emptyList()
        val arr = (fetch("/v2/comment/$episodeId?from=0&withRelated=true&chConvert=0")
            ?: return emptyList())["comments"]?.asArray() ?: return emptyList()
        return arr.mapNotNull { it.toComment() }
    }

    // ---------- 取数据 ----------

    /** 返回已经剥掉 `data` 外壳的对象；失败返回 null */
    private suspend fun fetch(path: String): JsonObject? {
        val body = relayGet(path) ?: return null
        return parsePayload(body)
    }

    /** 主/备线路依次试，成功的那个记下来 */
    private suspend fun relayGet(path: String): String? {
        for (gw in gatewaysOrdered()) {
            val body = relayGetOn(gw, path) ?: continue
            gateway = gw
            return body
        }
        return null
    }

    /**
     * 单次请求：token 失效（401）重登一次再试；302 只跟随 `Location` 取原生弹幕，
     * **不解析** query 里的 `urls`/`shift`（那是关联平台弹幕，本项目不拉）。
     */
    private suspend fun relayGetOn(gw: String, path: String): String? {
        val url = "$gw/api$path"
        var t = ensureToken(gw) ?: run {
            Diag.log("中转登录失败（$gw）")
            return null
        }
        var resp = rawGet(url, t) ?: run {
            Diag.log("中转 ${path.take(48)} 连不上（$gw）")
            return null
        }
        if (resp.code == 401) {
            Diag.log("中转返回 401，重登一次")
            token = null
            t = ensureToken(gw) ?: return null
            resp = rawGet(url, t) ?: return null
        }
        Diag.log("中转 ${path.take(48)} → HTTP ${resp.code} len=${resp.body?.length ?: 0}（$gw）")
        if (resp.code == 200) return resp.body

        val location = resp.location
        if (resp.code in 300..399 && !location.isNullOrBlank()) {
            return withContext(Dispatchers.IO) {
                runCatching {
                    // 关闭自动重定向后自己跟一次：Location 就是原生弹幕的完整地址
                    http.newCall(getRequest(location, null)).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                }.getOrNull()
            }
        }
        return null
    }

    private class RawResp(val code: Int, val body: String?, val location: String?)

    /**
     * 同步 `execute()` 必须离开主线程：调用方是 `viewModelScope`（主线程），
     * 直接跑会抛 NetworkOnMainThreadException 并被 runCatching 静默吃掉（2026-11-05 踩过）。
     */
    private suspend fun rawGet(url: String, token: String): RawResp? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(getRequest(url, token)).execute().use { resp ->
                RawResp(resp.code, resp.body?.string(), resp.header("Location"))
            }
        }.getOrElse { e ->
            Diag.log("请求失败 ${url.take(60)} ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    // ---------- 中转登录 ----------

    private suspend fun ensureToken(gw: String): String? {
        token?.let { return it }
        return loginMutex.withLock { token ?: login(gw) }
    }

    private suspend fun login(gw: String): String? {
        val body = buildJsonObject {
            put("userName", account.username)
            put("password", account.password)
        }.toString()
        val resp = withContext(Dispatchers.IO) {
            runCatching {
                http.newCall(
                    Request.Builder()
                        .url("$gw/api/v2/login")
                        .header("User-Agent", UA)
                        .header("Accept", "application/json")
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { r -> r.code to r.body?.string() }
            }.getOrNull()
        } ?: return null
        if (resp.first !in 200..299) {
            Diag.log("中转登录 HTTP ${resp.first}（$gw）")
            return null
        }
        val t = resp.second?.let { parsePayload(it)?.get("token")?.asString() }?.takeIf { it.isNotBlank() }
        if (t == null) {
            Diag.log("中转登录没有 token（$gw）")
            return null
        }
        token = t
        gateway = gw
        return t
    }

    /**
     * 账号自检（2026-11-05）：只做登录，验证账号密码对不对（顺带验证网关可达）。
     * 成功返回 token 长度描述，失败返回 null（详细原因已写进 Diag）。
     */
    suspend fun testLogin(): String? {
        for (gw in gatewaysOrdered()) {
            val t = login(gw) ?: continue
            gateway = gw
            return "登录成功（token ${t.length} 字符，$gw）"
        }
        return null
    }

    /** 已确认可用的网关排最前，其余按主→备 */
    private fun gatewaysOrdered(): List<String> = buildList {
        gateway?.let { add(it) }
        // 中转是 nipaplay 自建服务，地址写死：先主线路，不行再备线路
        add(RELAY_PRIMARY)
        add(RELAY_BACKUP)
    }.distinct()

    // ---------- 小工具 ----------

    private fun getRequest(url: String, token: String?): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .get()
            .build()

    /** 中转可能把结果包在 `data` 里，直接返回顶层也行；两种都认 */
    private fun parsePayload(body: String): JsonObject? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val inner = root["data"] as? JsonObject ?: return root
        val wrapped = listOf("animes", "bangumi", "comments", "token").none { root.containsKey(it) }
        return if (wrapped) inner else root
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun JsonElement.asObject(): JsonObject? = this as? JsonObject

    private fun JsonElement.asArray(): JsonArray? = this as? JsonArray

    private fun JsonElement.asString(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.str(key: String): String = this[key]?.asString().orEmpty()

    private fun JsonObject.int(key: String): Int = this[key]?.jsonPrimitive?.intOrNull ?: 0

    private fun JsonElement.toAnime(): AnimeItem? {
        val o = asObject() ?: return null
        val id = o.int("animeId")
        if (id <= 0) return null
        return AnimeItem(
            animeId = id,
            animeTitle = o.str("animeTitle"),
            type = o.str("type"),
            imageUrl = o.str("imageUrl"),
            episodeCount = o.int("episodeCount"),
            startDate = o.str("startDate"),
        )
    }

    private fun JsonObject.toBangumi(): BangumiInfo {
        val eps = (this["episodes"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.int("episodeId")
            if (id <= 0) return@mapNotNull null
            BangumiEpisode(
                episodeId = id,
                episodeTitle = o.str("episodeTitle"),
                // 中转有时给字符串有时给数字，统一成字符串（现有 DTO 就是 String）
                episodeNumber = o.str("episodeNumber"),
                airDate = o.str("airDate"),
            )
        }
        return BangumiInfo(animeId = int("animeId"), animeTitle = str("animeTitle"), episodes = eps)
    }

    private fun JsonElement.toComment(): CommentDto? {
        val o = asObject() ?: return null
        val p = o.str("p")
        if (p.isBlank()) return null
        return CommentDto(p = p, m = o.str("m"), cid = 0)
    }

    private companion object {
        /** 中转主/备线路 */
        const val RELAY_PRIMARY = "https://nipaplay.aimes-soft.com/dandanplay"
        const val RELAY_BACKUP = "http://43.142.85.190/dandanplay"

        const val UA = "fndanmaku (Android)"
    }
}
