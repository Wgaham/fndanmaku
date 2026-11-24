package com.wgaham.fndanmaku.data.danmu

import com.wgaham.fndanmaku.data.store.DanmuPrefs
import com.wgaham.fndanmaku.data.store.DanmuStore
import com.wgaham.fndanmaku.data.store.DdpAccount
import com.wgaham.fndanmaku.data.store.Settings
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * 弹幕数据层：匹配（含三段回退）+ 弹幕拉取与缓存。
 *
 * 匹配顺序按实测改过（docs/danmu-api.md §2）：
 * 拼接名 `番剧名 SxxExx` → 真实文件名 → 番剧名兜底。
 * 字幕组前缀 + `- 01` 这种写法服务端解析不出来，所以不能只信真实文件名。
 */
class DanmuRepo(
    private val settings: Settings,
    private val store: DanmuStore,
) {
    /** 一次尝试的记录，给 D7 的"未匹配"提示与排查用 */
    data class Attempt(
        val label: String,
        val fileName: String,
        val ok: Boolean,
        val detail: String = "",
    )

    data class ResolveOutcome(
        val attempts: List<Attempt>,
        val mapping: DanmuMapping?,
        /** 命中来自缓存映射，没有走网络 */
        val fromCache: Boolean = false,
        /** 三个源全被关掉了（设置里），不是"没匹配到" */
        val noSource: Boolean = false,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    // 弹幕服务是外部 HTTP，不带 Authx；超时按 docs/danmu-api.md §5 的 15s
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var api: DanmuApi? = null

    @Volatile
    private var apiBase: String? = null

    /** 弹弹play 原生通道（nipaplay 中转），按账号配置惰性重建 */
    @Volatile
    private var ddp: DdpSource? = null

    @Volatile
    private var ddpAccount: DdpAccount? = null

    /**
     * `host:port` + TOKEN → `http://host:port/{TOKEN}/api/v2/`。
     *
     * 这个输入框是手填的，实际会遇到的脏输入都兜住（2026-11-03 加固）：
     * - 全角冒号/斜杠（中文输入法打出来的 `：` `／`）→ 转半角
     * - 中间夹空格 → 去掉
     * - **没写端口（或只写了冒号、写了非数字端口）→ 一律补默认 9321**
     * - 粘了完整接口地址 `.../TOKEN/api/v2/`、重复贴了 scheme、首尾多余斜杠
     * 只要主机名还在就一定拼得出可用 baseUrl；主机名都没有才返回空串（调用方按"没配置"处理）。
     */
    fun buildBase(url: String, token: String): String {
        val normalized = normalizeHostInput(url)
        if (normalized.isEmpty()) return ""

        val schemeEnd = normalized.indexOf("://") + 3
        val head = normalized.substring(0, schemeEnd)
        var rest = normalized.substring(schemeEnd).trim('/')

        // 剥掉误粘贴的尾巴：.../api/v2 与 .../{TOKEN}
        if (rest.endsWith("/api/v2")) rest = rest.removeSuffix("/api/v2").trim('/')
        val authority = rest.substringBefore('/')
        var path = rest.substringAfter('/', "").trim('/')
        if (token.isNotBlank() && (path == token || path.startsWith("$token/"))) {
            path = path.removePrefix(token).trim('/')
        }

        // 端口兜底
        val host = authority.substringBefore(':').trim()
        if (host.isEmpty()) return ""
        val port = authority.substringAfter(':', "").trim()
        val authorityFixed = if (port.isNotEmpty() && port.all { it.isDigit() }) {
            "$host:$port"
        } else {
            "$host:$DEFAULT_PORT"
        }

        val pathPart = if (path.isEmpty()) "" else "/$path"
        val tokenPart = if (token.isBlank()) "" else "/$token"
        return "$head$authorityFixed$pathPart$tokenPart/api/v2/"
    }

    /** 全角转半角、去空白、补 scheme、同一个串里重复的 `://` 只留第一个 */
    private fun normalizeHostInput(raw: String): String {
        var s = raw.trim().replace('：', ':').replace('／', '/').filterNot { it.isWhitespace() }
        if (s.isEmpty()) return ""
        val idx = s.indexOf("://")
        if (idx > 0) {
            s = s.substring(0, idx + 3) + s.substring(idx + 3).replace("://", "")
        }
        s = s.trimEnd('/')
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        return s
    }

    private suspend fun apiOrNull(): DanmuApi? {
        val (url, token) = settings.danmuConfigOnce()
        val base = buildBase(url, token)
        if (base.isEmpty()) return null
        api?.takeIf { apiBase == base }?.let { return it }
        val retrofit = Retrofit.Builder()
            .baseUrl(base)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
        return retrofit.create(DanmuApi::class.java).also {
            api = it
            apiBase = base
        }
    }

    /**
     * 连通性自检（2026-11-05）：用**输入框里还没保存**的地址做一次真实搜索。
     * 返回命中条数；网络/解析失败会抛异常，由 UI 显示原因。
     */
    suspend fun testDanmuApi(url: String, token: String): Int {
        val base = buildBase(url, token)
        require(base.isNotEmpty()) { "地址为空" }
        val api = Retrofit.Builder()
            .baseUrl(base)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(DanmuApi::class.java)
        return api.searchAnime(TEST_KEYWORD).animes.size
    }

    /**
     * 中转账号自检：用**输入框里还没保存**的账号登录一次。
     * 成功返回描述文字（含 token 长度与命中的网关），失败返回 null。
     */
    suspend fun testRelayAccount(username: String, password: String): String? =
        DdpSource(DdpAccount(username.trim(), password), client, json).testLogin()

    /** 弹弹play 中转（需账号）。没填账号时返回的对象里一个通道都没有，调用方按空处理 */
    private suspend fun ddpSource(): DdpSource {
        val account = settings.ddpAccountOnce()
        ddp?.takeIf { ddpAccount == account }?.let { return it }
        return DdpSource(account, client, json).also {
            ddp = it
            ddpAccount = account
        }
    }

    /**
     * @param fnosKey 单集 guid
     * @param seasonKey 季 guid（play/info.parent_guid），手动绑定按它存
     * @param episodeNumber 当前集号，用来在季级绑定里换算 episodeId
     * @param candidates 按优先级排好的 (标签, fileName)，只给 danmu_api 的文件名匹配兜底用
     * @param tvTitle 飞牛**刮削好的番剧名**，直接拿去弹弹play 搜（不解析文件名）
     * @param seasonNumber 刮削好的季号，用来在多季番里挑对那一季
     * @param localEpisodeCount 本季集数（列表长度），同名多季/多部分时用它挑最像的那条
     *
     * 匹配顺序（2026-11-09 按用户要求重排优先级）：
     * 1. 本集被**手动指定**过（`matchedBy == "手动"`）
     * 2. 本季做过手动匹配 → 按集号换算（覆盖该季里自动匹配留下的单集映射）
     * 3. 自动匹配留下的单集映射（没有手动干预时才作数）
     * 4. **原生匹配**：剧名搜索 → 标题+季相似度 → 详情 → 按集号取 episodeId（有中转账号即可）
     * 5. 兜底：danmu_api 的 `/match`（配了才用；它擅长从怪文件名里抽季集，能补剧名对不上的情况）
     * 6. 都没有 → 手动匹配（D3）
     *
     * 为什么要区分「手动」和「自动」：手动匹配的唯一用途就是**纠正错配的自动结果**，
     * 所以它必须压过所有自动来源（包括之前已经落盘的自动映射）；否则自动匹配一旦写错过，
     * 用户手动改完只有当前这一集生效，同季其他集切过去还是错的（2026-11-09 用户反馈的问题）。
     */
    suspend fun resolve(
        fnosKey: String,
        seasonKey: String,
        episodeNumber: Int,
        candidates: List<Pair<String, String>>,
        tvTitle: String = "",
        seasonNumber: Int = 1,
        localEpisodeCount: Int = 0,
    ): ResolveOutcome {
        // 本集已有的映射（可能是自动匹配留下的，也可能是从季绑定换算来的）
        // 本地三张表都有内存镜像，首次访问仍要读文件，所以统一在 IO 上做（调用方是 UI 协程）
        val cached = withContext(Dispatchers.IO) {
            store.mapping(fnosKey)?.takeIf { it.episodeId > 0 }
        }

        // 1. 手动指定过这一集 → 直接用，压过下面所有自动来源
        if (cached != null && cached.matchedBy == MANUAL_SINGLE) {
            return ResolveOutcome(emptyList(), cached, fromCache = true)
        }

        // 2. 本季做过手动匹配 → 整季按集号换算。**每次重新算、不认第 3 步的缓存**：
        //    用户重新绑一次季，已经播过的集也要跟着变（缓存里那份是上一次绑定的结果）。
        withContext(Dispatchers.IO) { boundEpisode(fnosKey, seasonKey, episodeNumber) }?.let {
            return ResolveOutcome(emptyList(), it, fromCache = true)
        }

        // 3. 自动匹配留下的单集映射（手动没管到这集时才作数）
        if (cached != null) return ResolveOutcome(emptyList(), cached, fromCache = true)

        Diag.log("resolve 开始：title='$tvTitle' S$seasonNumber E$episodeNumber 本季集数=$localEpisodeCount")

        // 一个源都没配（既没 danmu_api 地址也没中转账号）时说清楚，别让用户以为"没匹配到"
        val (cfgUrl, cfgToken) = settings.danmuConfigOnce()
        val account = settings.ddpAccountOnce()
        val hasApi = buildBase(cfgUrl, cfgToken).isNotEmpty()
        if (!hasApi && !account.configured) {
            Diag.log("弹幕源都没配（danmu_api=$hasApi relay=${account.configured}）")
            return ResolveOutcome(
                listOf(Attempt("配置", "-", false, "弹幕源全部关闭")),
                null,
                noSource = true,
            )
        }

        // 4. 原生匹配：nipaplay 中转（有账号才有）。返回的是弹弹play 原生 ID，
        //    与 danmu_api 同一套，所以 mapping / 缓存 / 季绑定都能直接复用。
        nativeMatch(ddpSource(), tvTitle, seasonNumber, episodeNumber, localEpisodeCount)?.let { mapping ->
            withContext(Dispatchers.IO) { store.putMapping(fnosKey, mapping) }
            return ResolveOutcome(
                listOf(Attempt("剧名搜索", tvTitle, true, "episodeId=${mapping.episodeId}")),
                mapping,
            )
        }

        // 5. 兜底：danmu_api 的文件名匹配（配了才用）
        apiOrNull()?.let { api ->
            matchViaDanmuApi(api, candidates)?.let { (attempts, mapping) ->
                withContext(Dispatchers.IO) { store.putMapping(fnosKey, mapping) }
                return ResolveOutcome(attempts, mapping)
            }
        }

        Diag.log("resolve 未命中：剧名搜索 + danmu_api 都没结果")
        return ResolveOutcome(
            listOf(Attempt("剧名搜索", tvTitle, false, "剧名没搜到可用的集，可手动搜索")),
            null,
        )
    }

    /** danmu_api 的文件名匹配（兜底）。命中返回 (尝试记录, 映射)，未命中返回 null */
    private suspend fun matchViaDanmuApi(
        api: DanmuApi,
        candidates: List<Pair<String, String>>,
    ): Pair<List<Attempt>, DanmuMapping>? {
        val attempts = ArrayList<Attempt>(candidates.size)
        for ((label, fileName) in candidates) {
            if (fileName.isBlank()) continue
            val resp = runCatching { api.match(MatchReq(fileName)) }
                .getOrElse { e ->
                    attempts += Attempt(label, fileName, false, "请求失败：${e.message}")
                    continue
                }
            val hit = resp.matches.firstOrNull()
            if (resp.success && resp.isMatched && hit != null && hit.episodeId > 0) {
                val mapping = DanmuMapping(
                    episodeId = hit.episodeId,
                    animeId = hit.animeId,
                    animeTitle = hit.animeTitle,
                    episodeTitle = hit.episodeTitle,
                    shiftSec = hit.shift,
                    matchedBy = label,
                    updatedAt = System.currentTimeMillis(),
                )
                attempts += Attempt(label, fileName, true, "episodeId=${hit.episodeId}")
                return attempts to mapping
            }
            attempts += Attempt(
                label, fileName, false,
                if (resp.matches.isEmpty()) "isMatched=${resp.isMatched}" else "匹配到 ${resp.matches.size} 条但无有效 episodeId",
            )
        }
        return null
    }

    /**
     * 原生匹配（2026-11-05）：弹弹play 的 `/v2/match` 原生通道用不了（见 `docs/dandanplay-native.md`），
     * 而我们本来就有飞牛刮削好的**剧名 + 季 + 集**，所以直接搜：
     * **剧名搜索 → 标题+季相似度排序 → 详情取集表 → 按集号选 episodeId**。
     *
     * 不解析文件名是刻意的：`[LoliHouse] Saijo no Osewa - 01 [WebRip 1080p HEVC-10bit].mkv`
     * 这种串里猜季集，比直接信任刮削结果更容易出错（2026-11-05 用户指出）。
     */
    private suspend fun nativeMatch(
        src: DdpSource,
        tvTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
        localEpisodeCount: Int,
    ): DanmuMapping? {
        Diag.log("原生匹配：title='$tvTitle' S$seasonNumber E$episodeNumber 本季集数=$localEpisodeCount")
        if (tvTitle.isBlank()) {
            Diag.log("原生匹配跳过：剧名为空")
            return null
        }
        // 电影（`episode_number = 0`）在弹弹play 里就是"1 集"（实测「忍者蝙蝠侠」是
        // episodeId=…0001 / number=1 / title='剧场版'）。以前这里连 0 一起挡掉，
        // 结果是**电影永远不会发出搜索请求**，只能看"剧名没搜到"（2026-11-19 修）。
        val epNo = if (episodeNumber <= 0) 1 else episodeNumber

        val keywords = buildList {
            add(tvTitle)
            // 刮削名不带季标记、而弹弹play 按"第N季"命名时，补一个带季号的搜索词
            if (seasonNumber > 1) add("$tvTitle 第${seasonNumber}季")
        }

        for (kw in keywords) {
            val hits = src.searchAnime(kw)
            Diag.log("剧名搜索 '$kw' → ${hits.size} 条")
            if (hits.isEmpty()) continue
            val ranked = hits
                .map { it to (titleScore(it.animeTitle, tvTitle) + seasonHint(it.animeTitle, seasonNumber)) }
                .filter { it.second >= TITLE_MIN_SCORE }
                .sortedByDescending { it.second }
                .take(3)

            // 同名多季/多部分时（例如「无职转生Ⅱ 第一部分/第二部分」是两条番），
            // 用**本季集数**做最后一道判据：集数对得上的那条更可能是用户正在看的
            var best: Pair<DanmuMapping, Float>? = null
            for ((anime, base) in ranked) {
                val info = src.bangumi(anime.animeId) ?: continue
                // 只按**正片**选集：弹弹play 一部番常挂五六十条（OVA/特别篇/PV），
                // 直接拿全集列表按序号取会把番外当成第 22 集（2026-11-05 实测「虚构推理」64 条 / 正片 12 条）
                val main = mainEpisodes(info.episodes)
                val ep = pickEpisode(main, epNo) ?: continue
                val score = base + countBonus(main.size, localEpisodeCount)
                if (best == null || score > best.second) {
                    best = DanmuMapping(
                        episodeId = ep.episodeId,
                        animeId = anime.animeId,
                        animeTitle = anime.animeTitle,
                        episodeTitle = ep.episodeTitle,
                        shiftSec = 0.0,
                        matchedBy = "剧名搜索",
                        updatedAt = System.currentTimeMillis(),
                    ) to score
                }
            }
            best?.let { return it.first }

            // 单季对不上集号 → 试"飞牛把两季并成一季"的跨季兜底
            crossSeasonMatch(src, hits, tvTitle, epNo)?.let { return it }
        }
        return null
    }

    /**
     * 跨季兜底（2026-11-05）：飞牛有时把**分开播的两季刮成一季**（例：「虚构推理」24 集），
     * 而弹弹play 里是 S1（12 集）+ S2（12 集），拿 22 集去 S1 找必然扑空。
     *
     * 做法：把标题相近的候选（**不带季号惩罚**，否则第二季会被过滤）按季号升序排列，
     * 用「正片集数」逐季扣减集号——22 → 减掉 S1 的 12 → 落在 S2 第 10 集。
     *
     * 只在「集号超过第一季正片数」时才启用，避免把正常的按季编号（S2E1）算成 S1 的下一集。
     * 正片判定：标题带「第X话/第X集」才算，OVA/特别篇不占集号（拿不到集数时退回全集数）。
     */
    private suspend fun crossSeasonMatch(
        src: DdpSource,
        hits: List<AnimeItem>,
        tvTitle: String,
        episodeNumber: Int,
    ): DanmuMapping? {
        val candidates = hits
            .map { it to titleScore(it.animeTitle, tvTitle) }
            .filter { it.second >= TITLE_MIN_SCORE }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.animeId }
            .take(MAX_SEASON_CANDIDATES)

        // 同一部番的不同季是不同 animeId，所以要逐条拉详情
        val seasons = ArrayList<Pair<AnimeItem, List<BangumiEpisode>>>(candidates.size)
        for (anime in candidates) {
            val eps = src.bangumi(anime.animeId)?.episodes ?: continue
            val main = mainEpisodes(eps)
            if (main.isNotEmpty()) seasons += anime to main
        }
        if (seasons.size < 2) return null      // 本来就只有一季，不是这个场景
        seasons.sortBy { seasonIndexOf(it.first.animeTitle) }

        val firstCount = seasons.first().second.size
        if (episodeNumber <= firstCount) return null   // 集号还在第一季范围内，别乱推

        var remaining = episodeNumber
        for ((anime, main) in seasons) {
            if (remaining <= main.size) {
                val ep = main[remaining - 1]
                Diag.log(
                    "跨季兜底：'$tvTitle' E$episodeNumber → ${anime.animeTitle} 第 $remaining 集" +
                        "（本季正片 ${main.size} 集，已扣掉前面各季）"
                )
                return DanmuMapping(
                    episodeId = ep.episodeId,
                    animeId = anime.animeId,
                    animeTitle = anime.animeTitle,
                    episodeTitle = ep.episodeTitle,
                    shiftSec = 0.0,
                    matchedBy = "剧名搜索·跨季",
                    updatedAt = System.currentTimeMillis(),
                )
            }
            remaining -= main.size
        }
        Diag.log("跨季兜底未命中：'$tvTitle' E$episodeNumber 超出所有季合计集数")
        return null
    }

    /**
     * 正片集：标题带「第X话/第X集」才算，且**排除**迷你动画 / OVA / 特别篇 / 预告这些
     * （它们标题里也可能写「第2话」，实测「葬送的芙莉莲」58 条里混着迷你动画）。
     * 一个正片都认不出时退回全集，避免把"标题不带集号"的番当成 0 集。
     */
    private fun mainEpisodes(eps: List<BangumiEpisode>): List<BangumiEpisode> {
        val main = eps.filter {
            MAIN_EPISODE_TITLE.containsMatchIn(it.episodeTitle) &&
                !EXTRA_EPISODE_TITLE.containsMatchIn(it.episodeTitle)
        }
        return main.ifEmpty { eps }
    }

    /** 标题里的季号：第N季（含"第二季"）/ Season N / 罗马数字；认不出当第 1 季 */
    private fun seasonIndexOf(title: String): Int {
        SEASON_NUMBER_PATTERN.find(title)?.let { m ->
            val raw = m.groupValues[1].ifBlank { m.groupValues[2] }
            (raw.toIntOrNull() ?: chineseNumber(raw))?.let { return it }
        }
        SEASON_ROMAN.forEachIndexed { i, r -> if (title.contains(r)) return i + 1 }
        return 1
    }

    /** 十二以内够用了（弹弹play 标题最多写到"第十二季"） */
    private fun chineseNumber(s: String): Int? {
        if (s.isBlank()) return null
        val digits = mapOf(
            '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
            '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        if (s == "十") return 10
        if (s.length == 1) return digits[s[0]]
        // 十一 / 十二 … 二十
        val idx = s.indexOf('十')
        if (idx == 0) return 10 + (digits[s.getOrNull(1)] ?: 0)
        if (idx == 1) return (digits[s[0]] ?: return null) * 10 + (digits[s.getOrNull(2)] ?: 0)
        return null
    }

    /** 本季集数与候选番剧集数的吻合度加分（0 = 拿不到本地集数，不加不减） */
    private fun countBonus(candidateCount: Int, localCount: Int): Float {
        if (localCount <= 0 || candidateCount <= 0) return 0f
        val diff = kotlin.math.abs(candidateCount - localCount)
        return when {
            diff == 0 -> 0.3f
            diff <= 1 -> 0.15f
            diff >= localCount -> -0.4f
            else -> -0.1f
        }
    }

    /** 先按 episodeNumber 精确匹配；对不上（"1.5"/空）就退化成按顺序取第 N 个 */
    private fun pickEpisode(episodes: List<BangumiEpisode>, number: Int): BangumiEpisode? {
        episodes.firstOrNull { it.episodeNumber.toIntOrNull() == number }?.let { return it }
        return episodes.getOrNull(number - 1)
    }

    /** 0..1；相等 1、互相包含 0.85、否则按字符重合打折 */
    private fun titleScore(a: String, b: String): Float {
        val x = normalizeTitle(a)
        val y = normalizeTitle(b)
        if (x.isEmpty() || y.isEmpty()) return 0f
        if (x == y) return 1f
        if (x.contains(y) || y.contains(x)) return 0.85f
        val inter = x.toSet().count { c -> y.contains(c) }
        return inter.toFloat() / maxOf(x.length, y.length) * 0.8f
    }

    private fun normalizeTitle(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 季号提示（加在 [titleScore] 上）：
     * 多季番在弹弹play 里通常写成「无职转生Ⅱ ～…～」「XXX 第2季」「XXX Season 2」，
     * 刮削给的 `season_number` 正好能对上——命中本季 +0.2，明显是别的季 -0.4。
     * 认不出来就 0（不加分也不扣），交给标题相似度自己排。
     */
    private fun seasonHint(title: String, season: Int): Float {
        if (season <= 0) return 0f
        val lower = title.lowercase()
        val roman = SEASON_ROMAN.getOrNull(season - 1)
        val hitThis = lower.contains("第${season}季") ||
            lower.contains("season $season") ||
            lower.contains("${season}nd") ||
            lower.contains("${season}rd") ||
            lower.contains("${season}th") ||
            (roman != null && title.contains(roman))
        if (hitThis) return 0.2f
        val hasOther = SEASON_PATTERN.containsMatchIn(title)
        return if (hasOther) -0.4f else 0f
    }

    /** 季级绑定里按「当前集号 + 绑定偏移」找这一集的 episodeId，命中就顺手写成单集映射 */
    private fun boundEpisode(fnosKey: String, seasonKey: String, episodeNumber: Int): DanmuMapping? {
        if (seasonKey.isBlank() || episodeNumber <= 0) return null
        val binding = store.seasonBinding(seasonKey) ?: return null
        val target = episodeNumber + binding.numberOffset
        val ep = binding.episodes.firstOrNull { it.number == target } ?: return null
        if (ep.episodeId <= 0) return null
        val mapping = DanmuMapping(
            episodeId = ep.episodeId,
            animeId = binding.animeId,
            animeTitle = binding.animeTitle,
            episodeTitle = ep.title,
            shiftSec = 0.0,
            matchedBy = MANUAL_SEASON,
            updatedAt = System.currentTimeMillis(),
        )
        store.putMapping(fnosKey, mapping)
        return mapping
    }

    // ---------- 偏好 / 校准（播放页直接调，不再往 VM 里塞 Settings） ----------

    fun mapping(fnosKey: String): DanmuMapping? = store.mapping(fnosKey)

    suspend fun prefs(): DanmuPrefs = settings.danmuPrefsOnce()

    suspend fun setPrefs(prefs: DanmuPrefs) = settings.setDanmuPrefs(prefs)

    fun shiftOverride(seasonKey: String): Double = store.shiftOverride(seasonKey)

    fun putShiftOverride(seasonKey: String, sec: Double) = store.putShiftOverride(seasonKey, sec)

    // ---------- 手动匹配（D3） ----------

    suspend fun searchAnime(keyword: String): List<AnimeItem> {
        // 手动匹配面板：danmu_api（配了才用）→ 弹弹play 原生通道
        apiOrNull()?.let { api ->
            runCatching { api.searchAnime(keyword).animes }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return ddpSource().searchAnime(keyword)
    }

    /** 番剧的剧集列表（服务端已按集号排好，直接用） */
    suspend fun bangumi(animeId: Int): BangumiInfo {
        apiOrNull()?.let { api ->
            runCatching { api.bangumi(animeId).bangumi }.getOrNull()
                ?.takeIf { it.episodes.isNotEmpty() }?.let { return it }
        }
        return ddpSource().bangumi(animeId) ?: throw IllegalStateException("拿不到剧集列表")
    }

    /**
     * 手动选中的一集写进映射，**同时**按季记下整张剧集表 + 集号差值，
     * 这样同季其他集切过去会自动套用（2026-11-01 用户反馈的 bug）。
     */
    suspend fun saveManual(
        fnosKey: String,
        seasonKey: String,
        animeId: Int,
        animeTitle: String,
        localEpisodeNumber: Int,
        selected: BangumiEpisode,
        allEpisodes: List<BangumiEpisode>,
    ): DanmuMapping {
        val mapping = DanmuMapping(
            episodeId = selected.episodeId,
            animeId = animeId,
            animeTitle = animeTitle,
            episodeTitle = selected.episodeTitle,
            shiftSec = 0.0,
            matchedBy = MANUAL_SINGLE,
            updatedAt = System.currentTimeMillis(),
        )
        // 落盘在 IO 上做：写入是"读全量 → 改一条 → 写全量"，别占着 UI 线程
        withContext(Dispatchers.IO) { store.putMapping(fnosKey, mapping) }

        if (seasonKey.isNotBlank() && allEpisodes.isNotEmpty()) {
            val picked = selected.episodeNumber.toIntOrNull() ?: 0
            val offset = if (picked > 0 && localEpisodeNumber > 0) picked - localEpisodeNumber else 0
            withContext(Dispatchers.IO) {
                store.putSeasonBinding(
                    seasonKey,
                    SeasonBinding(
                        animeId = animeId,
                        animeTitle = animeTitle,
                        numberOffset = offset,
                        episodes = allEpisodes.mapNotNull { e ->
                            val n = e.episodeNumber.toIntOrNull() ?: return@mapNotNull null
                            BoundEpisode(number = n, episodeId = e.episodeId, title = e.episodeTitle)
                        },
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
        return mapping
    }

    fun seasonBinding(seasonKey: String): SeasonBinding? = store.seasonBinding(seasonKey)

    /** 24h 内用本地缓存，避免 `/comment` 每分钟 3 次的限流 */
    suspend fun comments(episodeId: Int): List<DanmakuItem> {
        // 单集缓存 JSON 有 200 KB 上下（约 2000 条），解析必须离开主线程（2026-11-09）
        val cached = withContext(Dispatchers.IO) { store.cache(episodeId) }
        if (cached != null && System.currentTimeMillis() - cached.fetchedAt < CACHE_TTL_MS) {
            return cached.comments
        }
        // danmu_api（配了才用）失败或返回空 → 弹弹play 中转
        val dtos = apiOrNull()
            ?.let { api -> runCatching { api.comments(episodeId).comments }.getOrNull() }
            .orEmpty()
            .ifEmpty { ddpSource().comments(episodeId) }
        Diag.log("comments($episodeId) → ${dtos.size} 条")
        if (dtos.isEmpty()) return cached?.comments.orEmpty()

        val items = dtos.mapNotNull { dto ->
            val parts = dto.p.split(",")
            if (parts.size < 3) return@mapNotNull null
            val time = parts[0].toFloatOrNull() ?: return@mapNotNull null
            DanmakuItem(
                timeSec = time,
                text = dto.m,
                mode = parts[1].toIntOrNull() ?: 1,
                color = parts[2].toIntOrNull() ?: 0xFFFFFF,
            )
        }
        withContext(Dispatchers.IO) {
            store.putCache(
                DanmuCache(
                    episodeId = episodeId,
                    count = items.size,
                    // 原生通道不返回片长，规划本来也不用它
                    videoDuration = 0.0,
                    fetchedAt = System.currentTimeMillis(),
                    comments = items,
                )
            )
        }
        return items    }

    companion object {
        private const val CACHE_TTL_MS = 24 * 60 * 60 * 1000L
        private const val DEFAULT_PORT = 9321

        /** 自检用的关键词（弹弹play / danmu_api 都稳定有结果） */
        const val TEST_KEYWORD = "无职转生"

        /**
         * 映射来源标记：`手动` = 用户点名了这一集；`手动·季映射` = 由手动匹配留下的季绑定按集号换算出来。
         * 两者都算"手动结果"，优先级高于任何自动匹配（见 [resolve] 的注释）。
         */
        private const val MANUAL_SINGLE = "手动"
        private const val MANUAL_SEASON = "手动·季映射"

        /** 原生匹配的标题相似度门槛；低于它宁可不匹配，也别挂错番的弹幕 */
        private const val TITLE_MIN_SCORE = 0.6f

        /** 跨季兜底最多看几个候选番（每条都要拉一次详情） */
        private const val MAX_SEASON_CANDIDATES = 4

        /** 正片集标题：第X话 / 第X集 / 「12.」
         *  只数这些，OVA、特别篇、PV 不占集号（2026-11-05 用户要求） */
        private val MAIN_EPISODE_TITLE = Regex("""第\s*\d+\s*[话話集]|^\s*\d+\s*[.、]""")

        /** 非正片标记：迷你动画 / OVA / 特别篇 / 预告等，不占集号 */
        private val EXTRA_EPISODE_TITLE = Regex(
            """迷你|OVA|OAD|特别篇|特別篇|番外|预告|預告|总集篇|總集篇|短片|\bPV\b|\bCM\b""",
            RegexOption.IGNORE_CASE,
        )

        /** 从标题里读季号 */
        private val SEASON_NUMBER_PATTERN =
            Regex("""第\s*([0-9一二三四五六七八九十]+)\s*季|season\s*(\d+)""", RegexOption.IGNORE_CASE)

        /** 罗马数字季标记（弹弹play 的第二季常写成 Ⅱ） */
        private val SEASON_ROMAN = listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ")

        /** 标题里的任意季标记：第N季 / Season N / 罗马数字 */
        private val SEASON_PATTERN = Regex("第[0-9一二三四五六七八九十]+季|season\\s*[0-9]+|[ⅠⅡⅢⅣⅤⅥ]", RegexOption.IGNORE_CASE)
    }
}
