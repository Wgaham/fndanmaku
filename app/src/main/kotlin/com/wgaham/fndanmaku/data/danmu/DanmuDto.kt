package com.wgaham.fndanmaku.data.danmu

import kotlinx.serialization.Serializable

/**
 * danmu_api 的 DTO（docs/danmu-api.md §2/§3）。
 * 全部字段给默认值：服务端不同版本会少字段，解析不能崩。
 */

@Serializable
data class MatchReq(val fileName: String)

@Serializable
data class MatchItem(
    val episodeId: Int = 0,
    val animeId: Int = 0,
    val animeTitle: String = "",
    val episodeTitle: String = "",
    val type: String = "",
    /** 弹幕时间轴偏移（秒），>0 表示弹幕整体延后 */
    val shift: Double = 0.0,
    val imageUrl: String = "",
)

@Serializable
data class MatchResp(
    val errorCode: Int = 0,
    val success: Boolean = false,
    val errorMessage: String = "",
    val isMatched: Boolean = false,
    val matches: List<MatchItem> = emptyList(),
)

@Serializable
data class CommentDto(
    /** "时间,模式,颜色(十进制RGB),[来源平台]" —— JSON 里只有 4 段 */
    val p: String = "",
    val m: String = "",
    val cid: Long = 0,
)

@Serializable
data class CommentResp(
    val count: Int = 0,
    val comments: List<CommentDto> = emptyList(),
    val videoDuration: Double = 0.0,
)

// ---------- 手动匹配（D3），结构按 2026-11-01 实测 ----------

@Serializable
data class AnimeItem(
    val animeId: Int = 0,
    val animeTitle: String = "",
    val type: String = "",
    val imageUrl: String = "",
    val episodeCount: Int = 0,
    val startDate: String = "",
    val rating: Double = 0.0,
)

@Serializable
data class SearchAnimeResp(
    val errorCode: Int = 0,
    val success: Boolean = false,
    val errorMessage: String = "",
    val animes: List<AnimeItem> = emptyList(),
)

@Serializable
data class BangumiEpisode(
    val episodeId: Int = 0,
    val episodeTitle: String = "",
    /** 服务端给的是字符串（"1"），不是数字 */
    val episodeNumber: String = "",
    val airDate: String = "",
)

@Serializable
data class BangumiInfo(
    val animeId: Int = 0,
    val animeTitle: String = "",
    val episodes: List<BangumiEpisode> = emptyList(),
)

@Serializable
data class BangumiResp(
    val errorCode: Int = 0,
    val success: Boolean = false,
    val errorMessage: String = "",
    val bangumi: BangumiInfo = BangumiInfo(),
)

/** 转换器输入（docs/danmu-api.md §7） */@Serializable
data class DanmakuItem(
    val timeSec: Float,
    val text: String,
    /** 1 滚动 / 4 底部 / 5 顶部 */
    val mode: Int,
    /** 十进制 RGB */
    val color: Int,
)

/** 映射表条目（filesDir/danmu/mapping.json），key 为 fnos itemGuid */
@Serializable
data class DanmuMapping(
    val episodeId: Int = 0,
    val animeId: Int = 0,
    val animeTitle: String = "",
    val episodeTitle: String = "",
    val shiftSec: Double = 0.0,
    val matchedBy: String = "",
    val updatedAt: Long = 0,
)

/**
 * 季级手动绑定（filesDir/danmu/season_bindings.json）。
 *
 * 手动匹配时用户选的是"这部番的某一集"，但一部番一季几十集，逐集手动选太痛苦。
 * 这里把该番的剧集表 + 集号差值存下来，切到同季任意一集时按集号自动换算 episodeId。
 */
@Serializable
data class SeasonBinding(
    val animeId: Int = 0,
    val animeTitle: String = "",
    /** 绑定时的集号差值 = 选中的 danmu 集号 - 当前播放的集号 */
    val numberOffset: Int = 0,
    val episodes: List<BoundEpisode> = emptyList(),
    val updatedAt: Long = 0,
)

@Serializable
data class BoundEpisode(
    val number: Int = 0,
    val episodeId: Int = 0,
    val title: String = "",
)

/** 弹幕缓存（filesDir/danmu/cache/{episodeId}.json） */
@Serializable
data class DanmuCache(
    val episodeId: Int = 0,
    val count: Int = 0,
    val videoDuration: Double = 0.0,
    val fetchedAt: Long = 0,
    val comments: List<DanmakuItem> = emptyList(),
)
