package com.wgaham.fndanmaku.data.danmu

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * baseUrl 形如 `http://{host}:9321/{TOKEN}/api/v2/`（docs/danmu-api.md §1）。
 * 这个服务不走飞牛的 Authx，鉴权只在路径里的 TOKEN。
 */
interface DanmuApi {

    @POST("match")
    suspend fun match(@Body body: MatchReq): MatchResp

    @GET("comment/{id}")
    suspend fun comments(
        @Path("id") episodeId: Int,
        @Query("format") format: String = "json",
        @Query("duration") duration: Boolean = true,
    ): CommentResp

    // ---- 手动匹配（D3），响应结构已按 2026-11-01 实测对齐 ----

    @GET("search/anime")
    suspend fun searchAnime(@Query("keyword") keyword: String): SearchAnimeResp

    @GET("bangumi/{id}")
    suspend fun bangumi(@Path("id") animeId: Int): BangumiResp
}
