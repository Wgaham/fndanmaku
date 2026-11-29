package com.wgaham.fndanmaku.data.fnos

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/**
 * 全部手写 data class，字段一律带默认值：私有协议字段不稳，宽松解析、解析失败不崩。
 * 字段来源：docs/fnos-protocol.md §3–§4
 */

@Serializable
data class Envelope<T>(
    val code: Int = 0,
    val msg: String = "",
    val data: T? = null,
)

@Serializable
data class LoginReq(
    val app_name: String = FnosConstants.CLIENT_NAME,
    val username: String,
    val password: String,
    // login 的 nonce 是业务字段，不是签名要求
    val nonce: String,
)

@Serializable
data class LoginData(val token: String = "")

/** 媒体库条目（mediadb/list） */
@Serializable
data class MediaLibrary(
    val guid: String = "",
    val title: String = "",
    /** 库本身通常 poster 为空，封面图在 posters[] 里（实测 2026-10-31） */
    val poster: String = "",
    val posters: List<String> = emptyList(),
    val category: String = "",
    val view_type: Int = 0,
) {
    fun cover(): String = poster.ifBlank { posters.firstOrNull().orEmpty() }
}

@Serializable
data class Tags(val type: List<String> = emptyList())

@Serializable
data class ItemListReq(
    val guid: String? = null,
    val ancestor_guid: String? = null,
    val tags: Tags = Tags(),
    val exclude_grouped_video: Int = 1,
    val sort_type: String = "DESC",
    val sort_column: String = "create_time",
    val page: Int = 1,
    val page_size: Int = 50,
)

@Serializable
data class ItemListData(
    val list: List<PlayListItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
)

/** 条目里的媒体信息，只取详情页要显示的清晰度标签（实测 `resolutions: ["1080p"]`） */
@Serializable
data class MediaStreamInfo(
    val resolutions: List<String> = emptyList(),
)

/**
 * 条目详情（`GET /item/{guid}`，2026-11-03 从影视网页版 JS 里挖出来）。
 *
 * 详情页要的**宽幅大图**只在这里有：`backdrops`（实测是单个路径字符串，3840×2160）。
 * `item/list` / `season/list` / `episode/list` / `play/info` 全都不返回这个字段，
 * 想在列表接口里省一次请求是做不到的。
 *
 * ⚠️ 只声明真正要用的字段。这个接口的字段类型相当参差（实测）：
 *   `genres` = `[13,3,4]`（数字数组，不是字符串）、`vote_average` = `"8.8602…"`（**字符串**）、
 *   `content_ratings` = `"TV-14"`、`production_countries` = `["JP"]`。
 * 一开始把 genres 写成 `List<String>`、vote_average 写成 `Double`，反序列化直接抛异常，
 * 被 `runCatching` 吃掉后大图就"神秘地"回落成了剧照（2026-11-03 踩到）。
 * 不用的字段一律不声明，靠 `ignoreUnknownKeys` 丢掉。
 */
@Serializable
data class ItemDetail(
    val guid: String = "",
    val title: String = "",
    val original_title: String = "",
    /** 宽幅主视觉路径（拼 `sys/img` 前缀即可取图） */
    val backdrops: String = "",
    /** 竖版海报路径，和列表接口的 poster 一致 */
    val posters: String = "",
    val overview: String = "",
    val release_date: String = "",
    val first_air_date: String = "",
    /**
     * `TV` / `Season` / `Episode` / `Movie`（2026-11-08 实测有）。
     * 详情页靠它判断"这个 guid 是不是季/集，需不需要往上找到剧"——
     * 从首页「继续观看」进来时 `play/list` 的 `parent_guid` 指向的是**季**，季下面没有 `season/list`。
     */
    val type: String = "",
    /** 上一层：集的 parent 是季，季的 parent 是剧，剧/电影为空 */
    val parent_guid: String = "",
    /**
     * 条目评分。**服务端给的是字符串**（"9.151781628315907"），而 `item/list` 那边给的是数字，
     * 所以用 `JsonPrimitive` 兜住两种形态（2026-11-08）。取用见 [vote]。
     */
    val vote_average: JsonPrimitive? = null,
) {
    /** 评分，拿不到就是 0（页面据此不显示评分那一行） */
    fun vote(): Double = vote_average?.content?.toDoubleOrNull() ?: 0.0
}

/** 影片/剧集条目公共结构（item/list、episode/list、play/list 共用） */
@Serializable
data class PlayListItem(
    val guid: String = "",
    val title: String = "",
    val type: String = "",
    val poster: String = "",
    val tv_title: String = "",
    val parent_title: String = "",
    val parent_guid: String = "",
    /** 1 = 已看 */
    val watched: Int = 0,
    /** 进度秒 */
    val ts: Double = 0.0,
    val duration: Double = 0.0,
    val episode_number: Int = 0,
    val season_number: Int = 0,
    val vote_average: Double = 0.0,
    val overview: String = "",
    val runtime: Int = 0,
    val air_date: String = "",
    val media_guid: String = "",
    /** 清晰度等媒体信息，详情页图文卡片右上角标用 */
    val media_stream: MediaStreamInfo = MediaStreamInfo(),
    /**
     * 详情页大图（宽幅主视觉，服务端实际存了 3840×2160 的一张）。
     * ⚠️ 2026-11-03 实测：`item/list` / `season/list` / `episode/list` / `play/info` 都**不返回**这个字段，
     * 路径是从官方客户端的图片请求里拿到的。这里先留着宽松解析——服务端哪天吐了就直接能用。
     */
    val backdrop: String = "",
    val number_of_seasons: Int = 0,
)

@Serializable
data class Season(
    val guid: String = "",
    val title: String = "",
    val season_number: Int = 0,
    val poster: String = "",
    val overview: String = "",
    /** 该季集数，实测在季列表里叫 `episode_number`（用来选默认季） */
    val episode_number: Int = 0,
    /**
     * 该季评分（2026-11-08 实测季列表就带，不用额外请求）：`season/list` 给的是**字符串**
     * （"9.151781628315907" / "9.230919068754465"），用 `JsonPrimitive` 吃住两种形态。取用见 [vote]。
     */
    val vote_average: JsonPrimitive? = null,
) {
    /** 该季评分，拿不到就是 0（详情页会回落到剧的评分） */
    fun vote(): Double = vote_average?.content?.toDoubleOrNull() ?: 0.0
}

// ---------- 播放链路（docs/fnos-protocol.md §5） ----------

@Serializable
data class PlayInfoReq(val item_guid: String)

@Serializable
data class PlayInfo(
    val guid: String = "",
    val media_guid: String = "",
    val video_guid: String = "",
    val audio_guid: String = "",
    /** 无字幕时常为 "_no_display_" */
    val subtitle_guid: String = FnosConstants.NO_SUBTITLE,
    /** 断点秒数 */
    val ts: Double = 0.0,
    val duration: Double = 0.0,
    /** 实测：单集时指向**季**的 guid，拿它调 episode/list 就是本季全部集（选集/下一集用） */
    val parent_guid: String = "",
    /** 条目详情：弹幕自动匹配要的 `tv_title` / `season_number` / `episode_number` 都在这里 */
    val item: PlayItemBrief = PlayItemBrief(),
)

@Serializable
data class PlayItemBrief(
    val guid: String = "",
    /** 单集标题 */
    val title: String = "",
    /** 番剧名（弹幕匹配的正主） */
    val tv_title: String = "",
    /** 季标题，常为"第 1 季" */
    val parent_title: String = "",
    val season_number: Int = 0,
    val episode_number: Int = 0,
    val type: String = "",
)

@Serializable
data class StreamReq(
    val header: Map<String, List<String>> = mapOf(
        "User-Agent" to listOf("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
    ),
    val level: Int = 1,
    val media_guid: String,
    /** 任意稳定字符串的 md5 即可 */
    val ip: String,
    val nonce: String,
)

@Serializable
data class Quality(
    val bitrate: Int = 0,
    val resolution: String = "",
    // progressive 实测同一响应里既有 true 也有 1（类型不稳定）；本项目不用，跳过解析
    val is_m3u8: Boolean = false,
)

@Serializable
data class VideoStream(
    val codec_name: String = "",
    val bit_depth: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val dv_profile: Int = 0,
)

@Serializable
data class AudioStream(
    val guid: String = "",
    val codec_name: String = "",
    val channels: Int = 0,
    val language: String = "",
    val title: String = "",
    /** 实测是 0/1 整数，不是 bool */
    val is_default: Int = 0,
)

@Serializable
data class SubtitleStream(
    val guid: String = "",
    val title: String = "",
    val language: String = "",
    val codec_name: String = "",
    /** 实测是 0/1 整数 */
    val is_external: Int = 0,
    val is_default: Int = 0,
)

@Serializable
data class FileStream(
    val size: Long = 0,
    val path: String = "",
    /** 真实文件名，danmu 匹配素材 */
    val file_name: String = "",
)

@Serializable
data class StreamInfo(
    val qualities: List<Quality> = emptyList(),
    val video_stream: VideoStream = VideoStream(),
    val audio_streams: List<AudioStream> = emptyList(),
    val subtitle_streams: List<SubtitleStream> = emptyList(),
    val file_stream: FileStream = FileStream(),
)

/**
 * 「标记已看 / 取消已看」请求体（2026-11-29 实测）。
 *
 * ⚠️ `item_guid` 传**集** guid 只改该集；传**季 / 剧** guid 服务端会**级联**到其下全部集，
 * 且每集的 `ts`（播放进度）一并清零、取消也不恢复。详见 docs/fnos-protocol.md §4 结论 2。
 */
@Serializable
data class WatchedReq(
    val item_guid: String = "",
)

@Serializable
data class RecordReq(
    val item_guid: String = "",
    val media_guid: String = "",
    val video_guid: String = "",
    val audio_guid: String = "",
    val subtitle_guid: String = FnosConstants.NO_SUBTITLE,
    /** 实测：传浮点会被服务端判为非法返回 code=-4，必须是整数秒 */
    val ts: Int = 0,
    val duration: Int = 0,
    val resolution: String? = null,
    val bitrate: Int? = null,
)
